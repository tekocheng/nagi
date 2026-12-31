package com.dev.nagi.data.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import com.dev.nagi.BuildConfig
import com.dev.nagi.shizuku.IShellLineCallback
import com.dev.nagi.shizuku.INagiShellService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class ShizukuStatus(val label: String) {
    NOT_INSTALLED("Not installed"),
    NOT_RUNNING("Stopped"),
    UNAUTHORIZED("Permission needed"),
    READY_ADB("Shizuku (ADB)"),
    READY_ROOT("Shizuku (Root)");

    val isReady: Boolean get() = this == READY_ADB || this == READY_ROOT
}

data class ShizukuExecResult(
    val exitCode: Int,
    val lines: List<String>,
)

object ShizukuBridge {
    private const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQUEST_CODE = 0x4E47
    private const val STATUS_CACHE_TTL_NS = 1_500_000_000L

    private val initialized = AtomicBoolean(false)
    private val statusGen = AtomicLong(0L)
    @Volatile private var cachedStatus: ShizukuStatus? = null
    @Volatile private var cachedStatusAtNs: Long = 0L
    private val bindLock = Any()
    private val bindOpLock = Any()
    private val bindingInFlight = AtomicBoolean(false)
    private val appContextRef = AtomicReference<Context?>(null)
    private val serviceRef = AtomicReference<INagiShellService?>(null)
    private val bindLatchRef = AtomicReference<CountDownLatch?>(null)
    private val onStateChangedCallback = AtomicReference<(() -> Unit)?>(null)
    private var bindGeneration: Long = 0L
    private var linkedBinder: IBinder? = null
    private var linkedDeathRecipient: IBinder.DeathRecipient? = null

    private val _status = MutableStateFlow(ShizukuStatus.NOT_INSTALLED)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private fun unlinkDeathRecipientLocked() {
        val oldBinder = linkedBinder
        val oldRecipient = linkedDeathRecipient
        linkedBinder = null
        linkedDeathRecipient = null
        if (oldBinder != null && oldRecipient != null) {
            runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
        }
    }

    private fun invalidateStatusCache() {
        statusGen.incrementAndGet()
        cachedStatus = null
        cachedStatusAtNs = 0L
    }

    private fun getStatusCached(): ShizukuStatus {
        val snap = cachedStatus
        if (snap != null && (System.nanoTime() - cachedStatusAtNs) in 0L..STATUS_CACHE_TTL_NS) {
            return snap
        }
        return refreshStatus()
    }

    private fun clearServiceLocked(expected: INagiShellService? = null): Boolean {
        val cleared = if (expected != null) {
            serviceRef.compareAndSet(expected, null)
        } else {
            serviceRef.getAndSet(null) != null
        }
        if (cleared || expected == null) {
            unlinkDeathRecipientLocked()
            invalidateStatusCache()
            bindGeneration++
            bindingInFlight.set(false)
            bindLatchRef.getAndSet(null)?.countDown()
        }
        return cleared
    }

    private fun invalidateDeadService(expected: INagiShellService) {
        synchronized(bindLock) { clearServiceLocked(expected = expected) }
    }

    private fun unbindAndInvalidate(expected: INagiShellService? = null, removeService: Boolean = false) {
        val shouldUnbind = synchronized(bindLock) {
            if (expected != null) clearServiceLocked(expected = expected) else {
                clearServiceLocked(expected = null)
                true
            }
        }
        if (!shouldUnbind) return
        val ctx = appContextRef.get() ?: return
        synchronized(bindOpLock) {
            runCatching { Shizuku.unbindUserService(buildUserServiceArgs(ctx), serviceConnection, removeService) }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        invalidateStatusCache()
        refreshStatus()
        if (_status.value.isReady) bindServiceAsync()
        onStateChangedCallback.get()?.invoke()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(bindLock) { clearServiceLocked(expected = null) }
        refreshStatus()
        onStateChangedCallback.get()?.invoke()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == PERMISSION_REQUEST_CODE) {
            invalidateStatusCache()
            refreshStatus()
            if (_status.value.isReady) bindServiceAsync()
            onStateChangedCallback.get()?.invoke()
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val iface = if (service != null && runCatching { service.pingBinder() }.getOrDefault(false)) {
                runCatching { INagiShellService.Stub.asInterface(service) }.getOrNull()
            } else {
                null
            }
            var boundIface = iface
            var deathRecipient: IBinder.DeathRecipient? = null
            val diedEarly = AtomicBoolean(false)
            if (service != null && boundIface != null) {
                val recipient = IBinder.DeathRecipient {
                    diedEarly.set(true)
                    val wasCurrent = synchronized(bindLock) {
                        if (linkedBinder === service || serviceRef.get()?.asBinder() === service) {
                            clearServiceLocked(expected = null)
                            true
                        } else {
                            false
                        }
                    }
                    if (wasCurrent) {
                        refreshStatus()
                        onStateChangedCallback.get()?.invoke()
                    }
                }
                if (runCatching { service.linkToDeath(recipient, 0); true }.getOrDefault(false)) {
                    deathRecipient = recipient
                } else {
                    boundIface = null
                }
            }
            synchronized(bindLock) {
                val staleOrDead = diedEarly.get() ||
                    !bindingInFlight.get() ||
                    (boundIface != null && service != null && !runCatching { service.pingBinder() }.getOrDefault(false))
                if (staleOrDead) {
                    if (service != null && deathRecipient != null) runCatching { service.unlinkToDeath(deathRecipient, 0) }
                    bindingInFlight.set(false)
                    bindLatchRef.getAndSet(null)?.countDown()
                } else {
                    unlinkDeathRecipientLocked()
                    bindingInFlight.set(false)
                    serviceRef.set(boundIface)
                    if (boundIface != null && service != null && deathRecipient != null) {
                        linkedBinder = service
                        linkedDeathRecipient = deathRecipient
                    }
                    bindLatchRef.getAndSet(null)?.countDown()
                }
            }
            invalidateStatusCache()
            refreshStatus()
            onStateChangedCallback.get()?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) { clearServiceLocked(expected = null) }
            invalidateStatusCache()
        }
    }

    fun init(context: Context) {
        appContextRef.set(context.applicationContext)
        if (!initialized.compareAndSet(false, true)) {
            refreshStatus()
            return
        }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
        refreshStatus()
        if (_status.value.isReady) bindServiceAsync()
    }

    fun setOnStateChangedListener(listener: (() -> Unit)?) {
        onStateChangedCallback.set(listener)
    }

    fun refreshStatus(): ShizukuStatus {
        val genBefore = statusGen.get()
        val ctx = appContextRef.get()
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val computed = if (!binderAlive) {
            if (ctx != null && isShizukuPackageInstalled(ctx)) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        } else if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) {
            ShizukuStatus.NOT_RUNNING
        } else {
            val granted = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
            if (!granted) {
                ShizukuStatus.UNAUTHORIZED
            } else if (runCatching { Shizuku.getUid() }.getOrDefault(2000) == 0) {
                ShizukuStatus.READY_ROOT
            } else {
                ShizukuStatus.READY_ADB
            }
        }
        if (statusGen.get() == genBefore) {
            cachedStatusAtNs = System.nanoTime()
            cachedStatus = computed
        }
        if (_status.value != computed) _status.value = computed
        return computed
    }

    fun isReady(): Boolean = getStatusCached().isReady

    fun isRootUid(): Boolean = getStatusCached() == ShizukuStatus.READY_ROOT

    fun requestPermission(): Boolean {
        val current = refreshStatus()
        if (current.isReady) {
            bindServiceAsync()
            return true
        }
        if (current != ShizukuStatus.UNAUTHORIZED) return false
        return runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE); true }.getOrDefault(false)
    }

    private fun buildUserServiceArgs(ctx: Context): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShizukuShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shizuku")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

    private fun bindServiceAsync(): Pair<CountDownLatch, Long>? {
        val ctx = appContextRef.get() ?: return null
        if (!refreshStatus().isReady) return null
        val existing = serviceRef.get()
        if (existing != null && runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) return null
        val latch: CountDownLatch
        val gen: Long
        var shouldStartBind = false
        synchronized(bindLock) {
            val active = serviceRef.get()
            if (active != null && runCatching { active.asBinder().pingBinder() }.getOrDefault(false)) return null
            if (active != null) clearServiceLocked(expected = active)
            val inFlightLatch = bindLatchRef.get()
            if (bindingInFlight.get() && inFlightLatch != null) return inFlightLatch to bindGeneration
            latch = CountDownLatch(1)
            bindGeneration++
            gen = bindGeneration
            bindLatchRef.set(latch)
            bindingInFlight.set(true)
            shouldStartBind = true
        }
        if (shouldStartBind) {
            val ok = synchronized(bindOpLock) {
                val stillCurrent = synchronized(bindLock) { bindGeneration == gen && bindingInFlight.get() }
                if (!stillCurrent) false else runCatching {
                    Shizuku.bindUserService(buildUserServiceArgs(ctx), serviceConnection)
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                synchronized(bindLock) {
                    if (bindGeneration == gen) {
                        bindingInFlight.set(false)
                        bindLatchRef.compareAndSet(latch, null)
                    }
                }
                latch.countDown()
                return null
            }
        }
        return latch to gen
    }

    private fun ensureService(waitMs: Long = 3_500L): INagiShellService? {
        if (!refreshStatus().isReady) return null
        val current = serviceRef.get()
        if (current != null) {
            if (runCatching { current.asBinder().pingBinder() }.getOrDefault(false)) return current
            invalidateDeadService(current)
        }
        val bindTicket = bindServiceAsync()
        if (bindTicket != null) {
            val (latch, gen) = bindTicket
            val completed = runCatching { latch.await(waitMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!completed) {
                val unbindGen = synchronized(bindLock) {
                    if (serviceRef.get() == null && bindGeneration == gen) {
                        bindGeneration++
                        bindingInFlight.set(false)
                        bindLatchRef.compareAndSet(latch, null)
                        latch.countDown()
                        bindGeneration
                    } else {
                        -1L
                    }
                }
                if (unbindGen >= 0L) {
                    appContextRef.get()?.let { ctx ->
                        synchronized(bindOpLock) {
                            val stillSameGen = synchronized(bindLock) { bindGeneration == unbindGen && serviceRef.get() == null }
                            if (stillSameGen) {
                                runCatching { Shizuku.unbindUserService(buildUserServiceArgs(ctx), serviceConnection, false) }
                            }
                        }
                    }
                }
            }
        }
        return serviceRef.get()?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
    }

    fun execShell(script: String, timeoutMs: Long = 12_000L, retryOnDeadBinder: Boolean = false): ShizukuExecResult {
        val svc = ensureService() ?: return ShizukuExecResult(1, emptyList())
        return try {
            parseCommandEnvelope(svc.runCommand(script, timeoutMs))
        } catch (_: DeadObjectException) {
            unbindAndInvalidate(expected = svc, removeService = false)
            val rebound = ensureService() ?: return ShizukuExecResult(1, emptyList())
            if (!retryOnDeadBinder) return ShizukuExecResult(1, emptyList())
            try {
                parseCommandEnvelope(rebound.runCommand(script, timeoutMs))
            } catch (_: Throwable) {
                invalidateDeadService(rebound)
                ShizukuExecResult(1, emptyList())
            }
        } catch (_: Throwable) {
            if (!runCatching { svc.asBinder().pingBinder() }.getOrDefault(false)) invalidateDeadService(svc)
            ShizukuExecResult(1, emptyList())
        }
    }

    fun execShellCapture(script: String, timeoutMs: Long = 12_000L): List<String> {
        val res = execShell(script, timeoutMs, retryOnDeadBinder = true)
        return if (res.exitCode == 124) emptyList() else res.lines
    }

    fun execShellStreaming(
        script: String,
        onLine: (String) -> Unit,
        timeoutSeconds: Long = 180L,
        streamId: Int = 0,
    ): Int {
        val svc = ensureService() ?: run {
            onLine("! Shizuku service unavailable.")
            return 1
        }
        val timeoutMs = timeoutSeconds.coerceIn(1L, 1_800L) * 1_000L
        val cb = object : IShellLineCallback.Stub() {
            override fun onLine(line: String?) {
                if (!line.isNullOrBlank()) onLine(line)
            }
        }
        return try {
            svc.runStreamingWithId(streamId, script, timeoutMs, cb)
        } catch (exc: DeadObjectException) {
            unbindAndInvalidate(expected = svc, removeService = false)
            ensureService(waitMs = 2_000L)
            onLine("! Shizuku stream error: ${exc.message ?: exc.javaClass.simpleName}")
            1
        } catch (exc: Throwable) {
            if (!runCatching { svc.asBinder().pingBinder() }.getOrDefault(false)) invalidateDeadService(svc)
            onLine("! Shizuku stream error: ${exc.message ?: exc.javaClass.simpleName}")
            1
        }
    }

    fun cancelStream(streamId: Int) {
        if (streamId <= 0) return
        val svc = serviceRef.get() ?: return
        runCatching { svc.cancelStream(streamId) }
    }

    fun parseCommandEnvelope(raw: String?): ShizukuExecResult {
        if (raw.isNullOrEmpty()) return ShizukuExecResult(1, emptyList())
        val nl = raw.indexOf('\n')
        val header = if (nl >= 0) raw.substring(0, nl) else raw
        val body = if (nl >= 0 && nl + 1 < raw.length) raw.substring(nl + 1) else ""
        val rc = header.removePrefix("RC:").trim().toIntOrNull() ?: 1
        return ShizukuExecResult(rc, if (body.isEmpty()) emptyList() else body.split('\n'))
    }

    private fun isShizukuPackageInstalled(ctx: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
        true
    }.getOrDefault(false)
}
