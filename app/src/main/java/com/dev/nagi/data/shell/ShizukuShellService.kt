package com.dev.nagi.data.shell

import android.content.Context
import android.os.Process as AndroidProcess
import androidx.annotation.Keep
import com.dev.nagi.shizuku.IShellLineCallback
import com.dev.nagi.shizuku.INagiShellService
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

@Keep
class ShizukuShellService @JvmOverloads constructor(
    @Suppress("UNUSED_PARAMETER") context: Context? = null,
) : INagiShellService.Stub() {

    private val streamSeq = AtomicInteger(0)
    private val activeStreams = ConcurrentHashMap<Int, java.lang.Process>()

    private fun extractUnixPid(proc: java.lang.Process): Int? = runCatching {
        val f = proc.javaClass.getDeclaredField("pid")
        f.isAccessible = true
        (f.get(proc) as? Int)?.takeIf { it > 1 }
    }.getOrNull()

    private fun readParentPid(procEntry: File): Int? {
        val stat = runCatching { File(procEntry, "stat").readText() }.getOrNull()
        if (stat != null) {
            ShellRunner.parseProcStatTailFields(stat)?.getOrNull(1)?.toIntOrNull()?.let { return it }
        }
        val status = runCatching { File(procEntry, "status").readText() }.getOrNull() ?: return null
        return status.lineSequence()
            .firstOrNull { it.startsWith("PPid:") }
            ?.removePrefix("PPid:")?.trim()?.toIntOrNull()
    }

    private fun collectDescendantPids(rootPid: Int): List<Int> {
        val childrenByPpid = HashMap<Int, MutableList<Int>>()
        File("/proc").listFiles()?.forEach { entry ->
            val pid = entry.name.toIntOrNull() ?: return@forEach
            if (pid <= 1) return@forEach
            val ppid = readParentPid(entry) ?: return@forEach
            if (ppid > 1) childrenByPpid.getOrPut(ppid) { mutableListOf() }.add(pid)
        }
        val out = mutableListOf<Int>()
        val visited = HashSet<Int>().apply { add(rootPid) }
        val queue = ArrayDeque<Int>().apply { addLast(rootPid) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (child in childrenByPpid[cur].orEmpty()) {
                if (visited.add(child)) {
                    out.add(child)
                    queue.addLast(child)
                }
            }
        }
        return out
    }

    private fun terminateProcessTree(proc: java.lang.Process) {
        val pid = extractUnixPid(proc)
        if (pid != null) {
            runCatching {
                val descendants = collectDescendantPids(pid)
                for (i in descendants.indices.reversed()) {
                    runCatching { AndroidProcess.killProcess(descendants[i]) }
                }
            }
        }
        runCatching { proc.inputStream.close() }
        runCatching { proc.outputStream.close() }
        runCatching { proc.destroyForcibly() }
        if (pid != null) runCatching { AndroidProcess.killProcess(pid) }
    }

    override fun getUid(): Int = AndroidProcess.myUid()

    override fun runCommand(script: String?, timeoutMs: Long): String {
        val cleanScript = script?.trim().orEmpty()
        if (cleanScript.isEmpty()) return "RC:0\n"
        val boundedTimeout = timeoutMs.coerceIn(1_000L, 1_800_000L)
        return runCatching {
            val proc = ProcessBuilder("sh").redirectErrorStream(true).start()
            val token = -streamSeq.incrementAndGet()
            activeStreams[token] = proc
            val tailLines = ArrayDeque<String>()
            var totalChars = 0
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val line = ShellRunner.readLineBounded(reader, 8_192) ?: break
                            synchronized(tailLines) {
                                totalChars += line.length + 1
                                tailLines.addLast(line)
                                while (totalChars > MAX_BINDER_CHARS && tailLines.size > 1) {
                                    totalChars -= (tailLines.removeFirst().length + 1)
                                }
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val writerThread = Thread {
                runCatching {
                    proc.outputStream.bufferedWriter().use { w ->
                        w.write(cleanScript)
                        w.newLine()
                        w.write("exit")
                        w.newLine()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            try {
                if (!proc.waitFor(boundedTimeout, TimeUnit.MILLISECONDS)) {
                    terminateProcessTree(proc)
                    readerThread.join(1_000L)
                    writerThread.join(500L)
                    return@runCatching "RC:124\n"
                }
                readerThread.join(2_000L)
                if (readerThread.isAlive) {
                    terminateProcessTree(proc)
                    readerThread.join(500L)
                }
                writerThread.join(1_000L)
                val body = synchronized(tailLines) { tailLines.joinToString("\n") }
                "RC:${proc.exitValue()}\n$body"
            } finally {
                activeStreams.remove(token, proc)
            }
        }.getOrElse { exc ->
            "RC:1\n! Shizuku shell error: ${exc.message ?: exc.javaClass.simpleName}"
        }
    }

    override fun runStreamingWithId(
        streamId: Int,
        script: String?,
        timeoutMs: Long,
        callback: IShellLineCallback?,
    ): Int {
        val cleanScript = script?.trim().orEmpty()
        if (cleanScript.isEmpty()) return 0
        val boundedTimeout = timeoutMs.coerceIn(1_000L, 1_800_000L)
        return runCatching {
            val proc = ProcessBuilder("sh").redirectErrorStream(true).start()
            val token = if (streamId > 0) streamId else -streamSeq.incrementAndGet()
            activeStreams.put(token, proc)?.let { prev -> if (prev !== proc) terminateProcessTree(prev) }
            val doneLatch = CountDownLatch(1)
            val timedOut = AtomicBoolean(false)
            val watchdog = Thread {
                val ok = runCatching { doneLatch.await(boundedTimeout, TimeUnit.MILLISECONDS) }.getOrDefault(true)
                if (!ok) {
                    timedOut.set(true)
                    terminateProcessTree(proc)
                }
            }.apply {
                isDaemon = true
                start()
            }
            val writerThread = Thread {
                runCatching {
                    proc.outputStream.bufferedWriter().use { w ->
                        w.write(cleanScript)
                        w.newLine()
                        w.write("exit")
                        w.newLine()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            try {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val raw = ShellRunner.readLineBounded(reader, 4_096) ?: break
                            if (raw.isNotBlank() && callback != null) {
                                val delivered = runCatching { callback.onLine(raw.take(4_096)); true }.getOrDefault(false)
                                if (!delivered) {
                                    terminateProcessTree(proc)
                                    break
                                }
                            }
                        }
                    }
                }
                runCatching { writerThread.join(1_500L) }
                val rc = runCatching { proc.waitFor() }.getOrDefault(1)
                if (timedOut.get()) 124 else rc
            } finally {
                if (proc.isAlive) terminateProcessTree(proc)
                activeStreams.remove(token, proc)
                doneLatch.countDown()
                watchdog.interrupt()
            }
        }.getOrDefault(1)
    }

    override fun cancelStream(streamId: Int) {
        if (streamId <= 0) return
        activeStreams.remove(streamId)?.let { terminateProcessTree(it) }
    }

    override fun cancelActive() {
        val snap = activeStreams.values.toList()
        activeStreams.clear()
        snap.forEach { terminateProcessTree(it) }
    }

    override fun destroy() {
        cancelActive()
        exitProcess(0)
    }

    companion object {
        private const val MAX_BINDER_CHARS = 140_000
    }
}
