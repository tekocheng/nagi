package com.dev.nagi.data.shell

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class PrivilegeMode(val label: String) {
    ROOT("Root"),
    SHIZUKU_ROOT("Shizuku (Root)"),
    SHIZUKU_ADB("Shizuku (ADB)"),
    NONE("No shell access");

    val hasShell: Boolean get() = this != NONE
    val hasRoot: Boolean get() = this == ROOT || this == SHIZUKU_ROOT
}

object ShellRunner {
    private const val PID_MARKER_PREFIX = "__NAGI_SH_PID__="
    private const val MAX_CAPTURE_CHARS = 524_288
    internal const val MAX_SINGLE_LINE_CHARS = 16_384
    private val WHITESPACE_RE = Regex("\\s+")
    private val secureRandom = SecureRandom()
    private val rootProbeLock = Any()

    @Volatile var cachedDirectRoot: Boolean = false
        private set
    @Volatile var cachedSuMountMaster: Boolean? = null
        private set
    @Volatile private var directRootProbed = false

    private val activeRootShellPids = ConcurrentHashMap<AtomicReference<Process?>, Int>()
    private val activeRootShellStartTicks = ConcurrentHashMap<AtomicReference<Process?>, Long>()
    private val activeShizukuStreams = ConcurrentHashMap<AtomicReference<Process?>, Int>()
    private val shizukuStreamIdGen = AtomicInteger(1)

    val SAFE_PKG_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun parseRootTelemetryBatch(lines: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in lines) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim()
            if (key.isNotEmpty()) out[key] = line.substring(idx + 1).trim()
        }
        return out
    }

    fun shellQuote(raw: String): String = "'${raw.replace("'", "'\\''")}'"

    internal fun parseProcStatTailFields(statLine: String): List<String>? {
        val closeParen = statLine.lastIndexOf(')')
        if (closeParen <= 0 || closeParen + 1 >= statLine.length) return null
        val tail = statLine.substring(closeParen + 1).trim()
        return if (tail.isEmpty()) null else tail.split(WHITESPACE_RE)
    }

    private fun generatePidNonce(): String {
        val bytes = ByteArray(8)
        secureRandom.nextBytes(bytes)
        val hex = "0123456789abcdef"
        return buildString(16) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(hex[v ushr 4])
                append(hex[v and 0x0F])
            }
        }
    }

    private fun parseRootShellPidLine(line: String, expectedPrefix: String): Pair<Int, Long?>? {
        if (!line.startsWith(expectedPrefix)) return null
        val rest = line.removePrefix(expectedPrefix)
        val colonIdx = rest.indexOf(':')
        val pidStr = (if (colonIdx >= 0) rest.substring(0, colonIdx) else rest).trim()
        val pid = pidStr.toIntOrNull()?.takeIf { it > 1 } ?: return null
        val startTicks = if (colonIdx >= 0) {
            rest.substring(colonIdx + 1).trim().split(WHITESPACE_RE).getOrNull(19)?.toLongOrNull()?.takeIf { it > 0L }
        } else {
            null
        }
        return pid to startTicks
    }

    private fun resolveRootShellCommand(useMountMaster: Boolean): List<String> =
        if (useMountMaster) listOf("su", "--mount-master", "-c", "sh") else listOf("su", "-c", "sh")

    private fun probeSuUidZero(useMountMaster: Boolean): Boolean = runCatching {
        val cmd = if (useMountMaster) listOf("su", "--mount-master", "-c", "id -u") else listOf("su", "-c", "id -u")
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        if (!proc.waitFor(8, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            return@runCatching false
        }
        val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
        proc.exitValue() == 0 && out == "0"
    }.getOrDefault(false)

    fun checkRootAccess(): Boolean = synchronized(rootProbeLock) {
        if (probeSuUidZero(useMountMaster = true)) {
            cachedSuMountMaster = true
            cachedDirectRoot = true
            directRootProbed = true
            return@synchronized true
        }
        val ok = probeSuUidZero(useMountMaster = false)
        if (ok) cachedSuMountMaster = false
        cachedDirectRoot = ok
        directRootProbed = true
        ok
    }

    fun hasRootNow(forceProbe: Boolean = false): Boolean {
        if (!forceProbe && cachedDirectRoot) return true
        if (!forceProbe && ShizukuBridge.isRootUid()) return true
        return if (forceProbe || !directRootProbed) {
            checkRootAccess() || ShizukuBridge.isRootUid()
        } else {
            false
        }
    }

    fun detectPrivilegeMode(forceRootProbe: Boolean = false): PrivilegeMode {
        val direct = if (forceRootProbe || !directRootProbed) checkRootAccess() else cachedDirectRoot
        if (direct) return PrivilegeMode.ROOT
        return when (ShizukuBridge.refreshStatus()) {
            ShizukuStatus.READY_ROOT -> PrivilegeMode.SHIZUKU_ROOT
            ShizukuStatus.READY_ADB -> PrivilegeMode.SHIZUKU_ADB
            else -> PrivilegeMode.NONE
        }
    }

    private fun startRootShellProcess(): Process {
        val useMm = cachedSuMountMaster ?: run {
            checkRootAccess()
            cachedSuMountMaster == true
        }
        return ProcessBuilder(resolveRootShellCommand(useMm)).redirectErrorStream(true).start()
    }

    fun runShellCaptureChecked(script: String, timeoutSeconds: Long = 12L): Pair<Int, List<String>> {
        if (cachedDirectRoot || (!directRootProbed && checkRootAccess())) {
            return runRootCaptureChecked(script, timeoutSeconds)
        }
        if (ShizukuBridge.isReady()) {
            val res = ShizukuBridge.execShell(script, timeoutSeconds * 1_000L, retryOnDeadBinder = true)
            return res.exitCode to res.lines
        }
        return 2 to listOf("! Neither Root nor Shizuku is available.")
    }

    fun runShellStreaming(
        script: String,
        onLine: (String) -> Unit,
        timeoutSeconds: Long = 180L,
        activeProcessRef: AtomicReference<Process?>? = null,
        isCancelled: () -> Boolean = { false },
    ): Int {
        if (isCancelled()) return 130
        if (cachedDirectRoot || (!directRootProbed && checkRootAccess())) {
            return runRootStreaming(script, onLine, timeoutSeconds, activeProcessRef, isCancelled)
        }
        if (ShizukuBridge.isReady()) {
            return runShizukuStreamingTracked(script, onLine, timeoutSeconds, activeProcessRef, isCancelled)
        }
        onLine("! Neither Root nor Shizuku is available.")
        return 2
    }

    private fun runShizukuStreamingTracked(
        script: String,
        onLine: (String) -> Unit,
        timeoutSeconds: Long,
        activeProcessRef: AtomicReference<Process?>?,
        isCancelled: () -> Boolean,
    ): Int {
        if (isCancelled()) return 130
        if (activeProcessRef == null) {
            return ShizukuBridge.execShellStreaming(script, onLine, timeoutSeconds, streamId = 0, isCancelled = isCancelled)
        }
        val sid = shizukuStreamIdGen.getAndUpdate { cur -> if (cur >= Int.MAX_VALUE - 1) 1 else cur + 1 }
        activeShizukuStreams[activeProcessRef] = sid
        return try {
            ShizukuBridge.execShellStreaming(script, onLine, timeoutSeconds, streamId = sid, isCancelled = isCancelled)
        } finally {
            activeShizukuStreams.remove(activeProcessRef, sid)
        }
    }

    internal fun readLineBounded(reader: BufferedReader, maxChars: Int = MAX_SINGLE_LINE_CHARS): String? {
        val sb = StringBuilder(minOf(maxChars, 256))
        var sawAny = false
        while (true) {
            val ch = reader.read()
            if (ch == -1) return if (sawAny) sb.toString() else null
            sawAny = true
            if (ch == '\n'.code) return sb.toString()
            if (ch == '\r'.code) continue
            if (sb.length < maxChars) sb.append(ch.toChar())
        }
    }

    private fun buildKillTreeCommand(rootPid: Int, expectedStartTicks: Long?): String {
        val startGuard = if (expectedStartTicks != null && expectedStartTicks > 0L) {
            "if [ -r \"/proc/$rootPid/stat\" ]; then IFS= read -r _kst < \"/proc/$rootPid/stat\" 2>/dev/null || exit 0; set -- \${_kst##*) }; [ \"\${20}\" = \"$expectedStartTicks\" ] || exit 0; else exit 0; fi; "
        } else {
            ""
        }
        return "${startGuard}_q=\"$rootPid\"; _all=\"$rootPid\"; while [ -n \"\$_q\" ]; do set -- \$_q; _cur=\$1; shift; _q=\"\$*\"; for _p in /proc/[0-9]*; do [ -r \"\$_p/stat\" ] || continue; _id=\${_p##*/}; [ \"\$_id\" -gt 1 ] 2>/dev/null || continue; case \" \$_all \" in *\" \$_id \"*) continue;; esac; IFS= read -r _st < \"\$_p/stat\" 2>/dev/null || continue; set -- \${_st##*) }; [ \"\${2:-}\" = \"\$_cur\" ] || continue; _q=\"\$_q \$_id\"; _all=\"\$_id \$_all\"; done; done; for _id in \$_all; do kill -TERM \"\$_id\" 2>/dev/null || true; done; sleep 0.1; for _id in \$_all; do kill -KILL \"\$_id\" 2>/dev/null || true; done"
    }

    private fun killRootShellTreeAsync(rootPid: Int, expectedStartTicks: Long?) {
        if (rootPid <= 1) return
        val useMm = cachedSuMountMaster == true
        Thread {
            runCatching {
                val cmd = resolveRootShellCommand(useMm).dropLast(1) + buildKillTreeCommand(rootPid, expectedStartTicks)
                val devNull = ProcessBuilder.Redirect.to(File("/dev/null"))
                val killer = ProcessBuilder(cmd).redirectOutput(devNull).redirectError(devNull).start()
                killer.waitFor(2L, TimeUnit.SECONDS)
                if (killer.isAlive) killer.destroyForcibly()
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    fun runRootCaptureChecked(script: String, timeoutSeconds: Long = 12L): Pair<Int, List<String>> {
        if (!cachedDirectRoot) {
            return if (ShizukuBridge.isRootUid()) {
                val res = ShizukuBridge.execShell(script, timeoutSeconds * 1_000L, retryOnDeadBinder = true)
                res.exitCode to res.lines
            } else {
                2 to listOf("! Root access unavailable.")
            }
        }
        val lines = ArrayList<String>()
        var totalChars = 0
        val rc = runRootStreaming(
            script = script,
            onLine = { line ->
                synchronized(lines) {
                    if (totalChars + line.length + 1 <= MAX_CAPTURE_CHARS) {
                        lines.add(line)
                        totalChars += line.length + 1
                    }
                }
            },
            timeoutSeconds = timeoutSeconds,
        )
        return rc to synchronized(lines) { lines.toList() }
    }

    fun runRootStreaming(
        script: String,
        onLine: (String) -> Unit,
        timeoutSeconds: Long = 180L,
        activeProcessRef: AtomicReference<Process?>? = null,
        isCancelled: () -> Boolean = { false },
    ): Int {
        if (isCancelled()) return 130
        if (!cachedDirectRoot) {
            return if (ShizukuBridge.isRootUid()) {
                runShizukuStreamingTracked(script, onLine, timeoutSeconds, activeProcessRef, isCancelled)
            } else {
                onLine("! Root access unavailable.")
                2
            }
        }
        return runCatching {
            val proc = startRootShellProcess()
            val cancelled = AtomicBoolean(false)
            val killDispatched = AtomicBoolean(false)
            val capturedRootPid = AtomicInteger(0)
            val capturedStartTicks = AtomicReference<Long?>(null)
            fun dispatchKillOnce() {
                val pid = capturedRootPid.get()
                if (pid > 1 && killDispatched.compareAndSet(false, true)) {
                    killRootShellTreeAsync(pid, capturedStartTicks.get())
                }
            }
            activeProcessRef?.set(proc)
            if (isCancelled()) {
                cancelled.set(true)
                activeProcessRef?.compareAndSet(proc, null)
                runCatching { proc.outputStream.close() }
                runCatching { proc.inputStream.close() }
                runCatching { proc.destroyForcibly() }
                return@runCatching 130
            }
            val pidMarker = "$PID_MARKER_PREFIX${generatePidNonce()}:"
            val doneLatch = CountDownLatch(1)
            val timedOut = AtomicBoolean(false)
            val watchdog = Thread {
                val finishedInTime = runCatching { doneLatch.await(timeoutSeconds, TimeUnit.SECONDS) }.getOrDefault(true)
                if (!finishedInTime) {
                    timedOut.set(true)
                    cancelled.set(true)
                    dispatchKillOnce()
                    runCatching { proc.outputStream.close() }
                    runCatching { proc.inputStream.close() }
                    runCatching { proc.destroyForcibly() }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val writerThread = Thread {
                runCatching {
                    proc.outputStream.bufferedWriter().use { w ->
                        w.write("IFS= read -r _nagi_st < /proc/\$\$/stat 2>/dev/null || _nagi_st=''; echo \"$pidMarker\$\$:\${_nagi_st##*) }\"")
                        w.newLine()
                        w.write(script)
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
                // Swallow stream-closed IOException on cancel/timeout so the caller receives rc=124/130.
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val raw = readLineBounded(reader, MAX_SINGLE_LINE_CHARS) ?: break
                            val parsedPid = parseRootShellPidLine(raw, pidMarker)
                            if (parsedPid != null) {
                                if (capturedRootPid.compareAndSet(0, parsedPid.first)) {
                                    capturedStartTicks.set(parsedPid.second)
                                    val externallyCancelled = activeProcessRef != null && activeProcessRef.get() !== proc
                                    if (timedOut.get() || cancelled.get() || externallyCancelled || isCancelled()) {
                                        cancelled.set(true)
                                        dispatchKillOnce()
                                    } else if (activeProcessRef != null) {
                                        activeRootShellPids[activeProcessRef] = parsedPid.first
                                        parsedPid.second?.let { activeRootShellStartTicks[activeProcessRef] = it }
                                    }
                                }
                                continue
                            }
                            if (raw.isNotBlank()) onLine(raw)
                        }
                    }
                }
                runCatching { writerThread.join(1500L) }
                val rc = runCatching { proc.waitFor() }.getOrDefault(1)
                when {
                    timedOut.get() -> {
                        onLine("! Command timed out after ${timeoutSeconds}s.")
                        124
                    }
                    cancelled.get() || isCancelled() -> 130
                    else -> rc
                }
            } finally {
                val externallyCancelled = activeProcessRef != null && activeProcessRef.get() !== proc
                if (proc.isAlive || timedOut.get() || cancelled.get() || externallyCancelled || isCancelled()) {
                    val stillTracked = activeProcessRef == null || activeRootShellPids.containsKey(activeProcessRef)
                    if (stillTracked) dispatchKillOnce()
                    if (proc.isAlive) runCatching { proc.destroyForcibly() }
                }
                if (activeProcessRef != null) {
                    activeRootShellPids.remove(activeProcessRef)
                    activeRootShellStartTicks.remove(activeProcessRef)
                    activeProcessRef.compareAndSet(proc, null)
                }
                doneLatch.countDown()
                watchdog.interrupt()
            }
        }.getOrElse { exc ->
            onLine("! Root shell error: ${exc.message ?: exc.javaClass.simpleName}")
            1
        }
    }
}
