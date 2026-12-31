package com.dev.nagi.data.shell

import android.content.Context
import android.os.Process as AndroidProcess
import androidx.annotation.Keep
import com.dev.nagi.shizuku.INagiShellService
import com.dev.nagi.shizuku.IShellLineCallback
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Collections
import java.util.LinkedHashMap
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
    private val cancelledIds: MutableSet<Int> = Collections.synchronizedSet(
        Collections.newSetFromMap(object : LinkedHashMap<Int, Boolean>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?): Boolean = size > 64
        }),
    )

    private fun extractUnixPid(proc: java.lang.Process): Int? {
        runCatching {
            val f = proc.javaClass.getDeclaredField("pid")
            f.isAccessible = true
            (f.get(proc) as? Int)?.takeIf { it > 1 }
        }.getOrNull()?.let { return it }
        return PID_TOSTRING_RE.find(proc.toString())?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 1 }
    }

    private fun readStatFields(procEntry: File): List<String>? {
        val stat = runCatching { File(procEntry, "stat").readText() }.getOrNull() ?: return null
        return ShellRunner.parseProcStatTailFields(stat)
    }

    private fun collectDescendantPidsWithStart(rootPid: Int): List<Pair<Int, Long?>> {
        val childrenByPpid = HashMap<Int, MutableList<Pair<Int, Long?>>>()
        File("/proc").listFiles()?.forEach { entry ->
            val pid = entry.name.toIntOrNull() ?: return@forEach
            if (pid <= 1) return@forEach
            val fields = readStatFields(entry) ?: return@forEach
            val ppid = fields.getOrNull(1)?.toIntOrNull() ?: return@forEach
            val startTicks = fields.getOrNull(19)?.toLongOrNull()
            if (ppid > 1) childrenByPpid.getOrPut(ppid) { mutableListOf() }.add(pid to startTicks)
        }
        val out = mutableListOf<Pair<Int, Long?>>()
        val visited = HashSet<Int>().apply { add(rootPid) }
        val queue = ArrayDeque<Int>().apply { addLast(rootPid) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (child in childrenByPpid[cur].orEmpty()) {
                if (visited.add(child.first)) {
                    out.add(child)
                    queue.addLast(child.first)
                }
            }
        }
        return out
    }

    private fun killIfSameStart(pid: Int, expectedStartTicks: Long?) {
        if (expectedStartTicks != null) {
            val liveStart = readStatFields(File("/proc/$pid"))?.getOrNull(19)?.toLongOrNull()
            if (liveStart != expectedStartTicks) return
        }
        runCatching { AndroidProcess.killProcess(pid) }
    }

    private fun terminateProcessTree(proc: java.lang.Process) {
        val pid = extractUnixPid(proc)
        val rootStart = pid?.let { readStatFields(File("/proc/$it"))?.getOrNull(19)?.toLongOrNull() }
        if (pid != null) {
            runCatching {
                val descendants = collectDescendantPidsWithStart(pid)
                for (i in descendants.indices.reversed()) {
                    killIfSameStart(descendants[i].first, descendants[i].second)
                }
            }
        }
        runCatching { proc.inputStream.close() }
        runCatching { proc.outputStream.close() }
        runCatching { proc.destroyForcibly() }
        if (pid != null) killIfSameStart(pid, rootStart)
    }

    override fun runCommand(script: String?, timeoutMs: Long): String {
        val cleanScript = script?.trim().orEmpty()
        if (cleanScript.isEmpty()) return "RC:0\n"
        val boundedTimeout = timeoutMs.coerceIn(1_000L, 1_800_000L)
        return runCatching {
            val proc = ProcessBuilder("sh").redirectErrorStream(true).start()
            val token = -streamSeq.incrementAndGet()
            activeStreams[token] = proc
            // Retain head lines so leading key-value probe headers survive large dumpsys outputs.
            val headLines = ArrayList<String>()
            var totalChars = 0
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val line = ShellRunner.readLineBounded(reader, 8_192) ?: break
                            synchronized(headLines) {
                                if (totalChars + line.length + 1 <= MAX_BINDER_CHARS) {
                                    headLines.add(line)
                                    totalChars += line.length + 1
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
                runCatching { proc.waitFor(200L, TimeUnit.MILLISECONDS) }
                val rc = runCatching { proc.exitValue() }.getOrDefault(1)
                val body = synchronized(headLines) { headLines.joinToString("\n") }
                "RC:$rc\n$body"
            } finally {
                if (proc.isAlive) terminateProcessTree(proc)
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
        if (streamId > 0 && cancelledIds.remove(streamId)) return 130
        val boundedTimeout = timeoutMs.coerceIn(1_000L, 1_800_000L)
        return runCatching {
            val proc = ProcessBuilder("sh").redirectErrorStream(true).start()
            val token = if (streamId > 0) streamId else -streamSeq.incrementAndGet()
            activeStreams.put(token, proc)?.let { prev -> if (prev !== proc) terminateProcessTree(prev) }
            if (streamId > 0 && cancelledIds.remove(streamId)) {
                terminateProcessTree(proc)
                activeStreams.remove(token, proc)
                return@runCatching 130
            }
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
                runCatching { proc.waitFor(200L, TimeUnit.MILLISECONDS) }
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
        val proc = activeStreams.remove(streamId)
        if (proc != null) {
            terminateProcessTree(proc)
        } else {
            cancelledIds.add(streamId)
        }
    }

    private fun cancelActive() {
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
        private val PID_TOSTRING_RE = Regex("""\bpid=(\d+)\b""")
    }
}
