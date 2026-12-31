package com.dev.nagi.data.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import com.dev.nagi.BuildConfig
import com.dev.nagi.shizuku.INagiShellService
import com.dev.nagi.shizuku.IShellLineCallback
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
    private const val PERMISSION_REQUEST_CODE = 0x4E41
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

    private fun unlinkPair(pair: Pair<IBinder, IBinder.DeathRecipient>?) {
        if (pair != null) runCatching { pair.first.unlinkToDeath(pair.second, 0) }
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

    private fun clearServiceLocked(expected: INagiShellService? = null): Pair<Boolean, Pair<IBinder, IBinder.DeathRecipient>?> {
        val cleared = if (expected != null) {
            serviceRef.compareAndSet(expected, null)
        } else {
            serviceRef.getAndSet(null) != null
        }
        var oldLink: Pair<IBinder, IBinder.DeathRecipient>? = null
        if (cleared || expected == null) {
            val b = linkedBinder
            val r = linkedDeathRecipient
            linkedBinder = null
            linkedDeathRecipient = null
            if (b != null && r != null) oldLink = b to r
            invalidateStatusCache()
            bindGeneration++
            bindingInFlight.set(false)
            bindLatchRef.getAndSet(null)?.countDown()
        }
        return cleared to oldLink
    }

    private fun invalidateDeadService(expected: INagiShellService) {
        val oldLink = synchronized(bindLock) { clearServiceLocked(expected = expected).second }
        unlinkPair(oldLink)
    }

    private fun unbindAndInvalidate(expected: INagiShellService? = null, removeService: Boolean = false) {
        val (shouldUnbind, oldLink) = synchronized(bindLock) {
            if (expected != null) {
                clearServiceLocked(expected = expected)
            } else {
                val res = clearServiceLocked(expected = null)
                true to res.second
            }
        }
        unlinkPair(oldLink)
        if (!shouldUnbind) return
        val ctx = appContextRef.get() ?: return
        synchronized(bindOpLock) {
            runCatching { Shizuku.unbindUserService(buildUserServiceArgs(ctx), serviceConnection, removeService) }
        }
    }

    private val binderReceivedFired = AtomicBoolean(false)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderReceivedFired.set(true)
        invalidateStatusCache()
        refreshStatus()
        if (_status.value.isReady) bindServiceAsync()
        onStateChangedCallback.get()?.invoke()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        val oldLink = synchronized(bindLock) { clearServiceLocked(expected = null).second }
        unlinkPair(oldLink)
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
            val alive = service != null && runCatching { service.pingBinder() }.getOrDefault(false)
            val iface = if (alive) {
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
                    val (wasCurrent, oldLink) = synchronized(bindLock) {
                        if (linkedBinder === service || serviceRef.get()?.asBinder() === service) {
                            true to clearServiceLocked(expected = null).second
                        } else {
                            false to null
                        }
                    }
                    unlinkPair(oldLink)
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
            var oldLinkToUnlink: Pair<IBinder, IBinder.DeathRecipient>? = null
            var rejectedLink: Pair<IBinder, IBinder.DeathRecipient>? = null
            val stillAlive = boundIface == null || (service != null && runCatching { service.pingBinder() }.getOrDefault(false))
            synchronized(bindLock) {
                val staleOrDead = diedEarly.get() || !bindingInFlight.get() || !stillAlive
                if (staleOrDead) {
                    if (service != null && deathRecipient != null) rejectedLink = service to deathRecipient
                    bindingInFlight.set(false)
                    bindLatchRef.getAndSet(null)?.countDown()
                } else {
                    val b = linkedBinder
                    val r = linkedDeathRecipient
                    if (b != null && r != null) oldLinkToUnlink = b to r
                    linkedBinder = null
                    linkedDeathRecipient = null
                    bindingInFlight.set(false)
                    serviceRef.set(boundIface)
                    if (boundIface != null && service != null && deathRecipient != null) {
                        linkedBinder = service
                        linkedDeathRecipient = deathRecipient
                    }
                    bindLatchRef.getAndSet(null)?.countDown()
                }
            }
            unlinkPair(rejectedLink)
            unlinkPair(oldLinkToUnlink)
            invalidateStatusCache()
            refreshStatus()
            onStateChangedCallback.get()?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val oldLink = synchronized(bindLock) { clearServiceLocked(expected = null).second }
            unlinkPair(oldLink)
            invalidateStatusCache()
            refreshStatus()
            onStateChangedCallback.get()?.invoke()
        }
    }

    fun init(context: Context) {
        appContextRef.set(context.applicationContext)
        if (!initialized.compareAndSet(false, true)) {
            refreshStatus()
            return
        }
        binderReceivedFired.set(false)
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
        if (!binderReceivedFired.get()) {
            refreshStatus()
            if (_status.value.isReady) bindServiceAsync()
        }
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
            if (_status.value != computed) _status.value = computed
        }
        return computed
    }

    fun isReady(): Boolean = getStatusCached().isReady

    fun isRootUid(): Boolean = getStatusCached() == ShizukuStatus.READY_ROOT

    fun requestPermission(): Boolean {
        val current = refreshStatus()
        if (current.isReady) {
            bindServiceAsync()
            onStateChangedCallback.get()?.invoke()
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
        var oldLink: Pair<IBinder, IBinder.DeathRecipient>? = null
        synchronized(bindLock) {
            val active = serviceRef.get()
            if (active != null && active === existing) return null
            if (active != null) oldLink = clearServiceLocked(expected = active).second
            val inFlightLatch = bindLatchRef.get()
            if (bindingInFlight.get() && inFlightLatch != null) return inFlightLatch to bindGeneration
            latch = CountDownLatch(1)
            bindGeneration++
            gen = bindGeneration
            bindLatchRef.set(latch)
            bindingInFlight.set(true)
        }
        unlinkPair(oldLink)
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

    fun execShellStreaming(
        script: String,
        onLine: (String) -> Unit,
        timeoutSeconds: Long = 180L,
        streamId: Int = 0,
        isCancelled: () -> Boolean = { false },
    ): Int {
        if (isCancelled()) return 130
        val svc = ensureService() ?: run {
            onLine("! Shizuku service unavailable.")
            return 1
        }
        if (isCancelled()) return 130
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

    fun parseCommandEnvelope(raw: String?): ShizukuExecResult {
        if (raw.isNullOrEmpty()) return ShizukuExecResult(1, emptyList())
        val nl = raw.indexOf('\n')
        val header = if (nl >= 0) raw.substring(0, nl) else raw
        if (!header.startsWith("RC:")) return ShizukuExecResult(1, listOf(raw))
        val rc = header.removePrefix("RC:").trim().toIntOrNull() ?: 1
        val body = if (nl >= 0 && nl + 1 < raw.length) raw.substring(nl + 1) else ""
        return ShizukuExecResult(rc, if (body.isEmpty()) emptyList() else body.split('\n'))
    }

    private fun isShizukuPackageInstalled(ctx: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
        true
    }.getOrDefault(false)
}
