package com.dev.nagi.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dev.nagi.data.hyperos.HyperOsCoolDownStatus
import com.dev.nagi.data.hyperos.HyperOsDaemonStatus
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperPreset
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperStatus
import com.dev.nagi.data.hyperos.HyperOsSecurityCenterStatus
import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.hyperos.JoyoseOptimizerEngine
import com.dev.nagi.data.hyperos.JoyosePreset
import com.dev.nagi.data.hyperos.JoyoseStatusSnapshot
import com.dev.nagi.data.hyperos.ThemePreference
import com.dev.nagi.data.hyperos.XiaomiMsaAdBlockStatus
import com.dev.nagi.data.shell.PrivilegeMode
import com.dev.nagi.data.shell.ShellRunner
import com.dev.nagi.data.shell.ShizukuBridge
import com.dev.nagi.data.shell.ShizukuStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

enum class NagiTab(val label: String) {
    JOYOSE("Joyose"),
    POWER("Power"),
    DAEMON("Daemon"),
    ADS("Ads"),
}

enum class NagiConfirmAction {
    WIPE_JOYOSE_ROW,
    RESTORE_JOYOSE_STOCK,
    RESTORE_ALL_COOLDOWN,
    RESTORE_SECURITY_CENTER,
    BLOCK_ALL_ADS,
    RESTORE_ALL_ADS,
}

data class NagiUiState(
    val setupCompleted: Boolean = false,
    val wizardStep: Int = 0,
    val activeTab: NagiTab = NagiTab.JOYOSE,
    val privilege: PrivilegeMode = PrivilegeMode.NONE,
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val checkingAccess: Boolean = true,
    val themePref: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = true,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val banner: String = "",
    val isBannerError: Boolean = false,
    val logLines: List<String> = emptyList(),
    val logTotalCount: Int = 0,
    val pendingConfirm: NagiConfirmAction? = null,
    val joyose: JoyoseStatusSnapshot = JoyoseStatusSnapshot(),
    val powerKeeper: HyperOsPowerKeeperStatus = HyperOsPowerKeeperStatus(),
    val coolDown: HyperOsCoolDownStatus = HyperOsCoolDownStatus(),
    val daemon: HyperOsDaemonStatus = HyperOsDaemonStatus(),
    val securityCenter: HyperOsSecurityCenterStatus = HyperOsSecurityCenterStatus(),
    val msa: XiaomiMsaAdBlockStatus = XiaomiMsaAdBlockStatus(),
)

class NagiViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(HyperOsSuiteEngine.PREFS_NAME, Context.MODE_PRIVATE)
    private val refreshGen = AtomicLong(0L)
    private var refreshJob: Job? = null

    private val _state = MutableStateFlow(
        NagiUiState(
            setupCompleted = prefs.getBoolean(KEY_SETUP_COMPLETED, false),
            themePref = readInitialThemePref(),
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, true),
        ),
    )
    val state: StateFlow<NagiUiState> = _state.asStateFlow()

    init {
        ShizukuBridge.setOnStateChangedListener {
            refreshAll(forceRootProbe = false)
        }
        refreshAll(forceRootProbe = true)
    }

    override fun onCleared() {
        ShizukuBridge.setOnStateChangedListener(null)
        refreshJob?.cancel()
        super.onCleared()
    }

    private fun readInitialThemePref(): ThemePreference {
        val stored = prefs.getString(KEY_THEME_PREF, null)
        if (stored != null) {
            return ThemePreference.entries.firstOrNull { it.name == stored } ?: ThemePreference.SYSTEM
        }
        if (prefs.contains(KEY_LEGACY_DARK_THEME)) {
            return if (prefs.getBoolean(KEY_LEGACY_DARK_THEME, true)) ThemePreference.DARK else ThemePreference.LIGHT
        }
        return ThemePreference.SYSTEM
    }

    fun setThemePreference(pref: ThemePreference) {
        prefs.edit().putString(KEY_THEME_PREF, pref.name).apply()
        _state.update { it.copy(themePref = pref) }
    }

    fun cycleTheme(currentlyDark: Boolean) {
        val next = if (currentlyDark) ThemePreference.LIGHT else ThemePreference.DARK
        setThemePreference(next)
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply()
        _state.update { it.copy(dynamicColor = enabled) }
    }

    fun setWizardStep(step: Int) {
        _state.update { it.copy(wizardStep = step.coerceIn(0, 2)) }
    }

    fun openSetupWizard() {
        _state.update { it.copy(setupCompleted = false, wizardStep = 0) }
    }

    fun completeSetupWizard() {
        prefs.edit().putBoolean(KEY_SETUP_COMPLETED, true).apply()
        _state.update { it.copy(setupCompleted = true, wizardStep = 0) }
    }

    fun selectTab(tab: NagiTab) {
        _state.update { it.copy(activeTab = tab) }
    }

    fun requestConfirm(action: NagiConfirmAction) {
        _state.update { it.copy(pendingConfirm = action) }
    }

    fun dismissConfirm() {
        _state.update { it.copy(pendingConfirm = null) }
    }

    fun executePendingConfirm() {
        val action = _state.value.pendingConfirm ?: return
        _state.update { it.copy(pendingConfirm = null) }
        when (action) {
            NagiConfirmAction.WIPE_JOYOSE_ROW -> applyJoyosePreset(JoyosePreset.WIPE_BOOSTER_ROW)
            NagiConfirmAction.RESTORE_JOYOSE_STOCK -> restoreJoyoseStock()
            NagiConfirmAction.RESTORE_ALL_COOLDOWN -> restoreAllCoolDown()
            NagiConfirmAction.RESTORE_SECURITY_CENTER -> restoreSecurityCenterStock()
            NagiConfirmAction.BLOCK_ALL_ADS -> blockAllAds()
            NagiConfirmAction.RESTORE_ALL_ADS -> restoreAllAds()
        }
    }

    fun dismissBanner() {
        _state.update { it.copy(banner = "") }
    }

    fun requestShizukuPermission() {
        if (!ShizukuBridge.requestPermission()) {
            report("Open Shizuku and start the service first.", isError = true)
        }
    }

    fun refreshAll(forceRootProbe: Boolean = true) {
        val myGen = refreshGen.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(checkingAccess = true, loading = true) }
            try {
                val app = getApplication<Application>()
                val (priv, shz) = withContext(Dispatchers.IO) {
                    ShellRunner.detectPrivilegeMode(forceRootProbe = forceRootProbe) to ShizukuBridge.status.value
                }
                if (refreshGen.get() != myGen) return@launch

                val joyoseD = async {
                    safeProbe("Joyose probe failed") { JoyoseOptimizerEngine.probeJoyoseStatus(app, priv.hasRoot) }
                        .getOrElse { exc -> JoyoseStatusSnapshot(lastError = exc.message ?: "Joyose probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                }
                val pkD = async {
                    safeProbe("PowerKeeper probe failed") { HyperOsSuiteEngine.probePowerKeeper(app, priv.hasRoot) }
                        .getOrElse { exc -> HyperOsPowerKeeperStatus(lastError = exc.message ?: "PowerKeeper probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                }
                val coolD = async {
                    safeProbe("Cool-down probe failed") { HyperOsSuiteEngine.probeHyperOsCoolDown(app, priv.hasRoot) }
                        .getOrElse { exc -> HyperOsCoolDownStatus(lastError = exc.message ?: "Cool-down probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                }
                val daemonD = async {
                    safeProbe("Daemon probe failed") { HyperOsSuiteEngine.probeSystemDaemon(app, priv.hasRoot) }
                        .getOrElse { exc -> HyperOsDaemonStatus(lastError = exc.message ?: "Daemon probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                }
                val scD = async {
                    safeProbe("Security Center probe failed") { HyperOsSuiteEngine.probeSecurityCenter(app, priv.hasRoot) }
                        .getOrElse { exc -> HyperOsSecurityCenterStatus(lastError = exc.message ?: "Security Center probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                }
                val msaD = async {
                    safeProbe("MSA probe failed") { HyperOsSuiteEngine.probeXiaomiMsaStatus(app, priv.hasShell, priv.hasRoot) }
                        .getOrElse { exc -> XiaomiMsaAdBlockStatus(lastError = exc.message ?: "Ad package probe failed.", loaded = true, shellProbed = priv.hasShell, rootProbed = priv.hasRoot) }
                }

                val joyose = joyoseD.await()
                val pk = pkD.await()
                val cool = coolD.await()
                val daemon = daemonD.await()
                val sc = scD.await()
                val msa = msaD.await()
                if (refreshGen.get() != myGen) return@launch

                _state.update {
                    it.copy(
                        privilege = priv,
                        shizukuStatus = shz,
                        checkingAccess = false,
                        loading = false,
                        joyose = joyose,
                        powerKeeper = pk,
                        coolDown = cool,
                        daemon = daemon,
                        securityCenter = sc,
                        msa = msa,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (refreshGen.get() == myGen) {
                    _state.update { it.copy(checkingAccess = false, loading = false) }
                    report(t.message?.takeIf { it.isNotBlank() } ?: "Refresh failed.", isError = true)
                }
            }
        }
    }

    private suspend fun refreshTabSlice(tab: NagiTab) {
        val myGen = refreshGen.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = null
        val app = getApplication<Application>()
        val priv = _state.value.privilege
        _state.update { it.copy(loading = true) }
        try {
            when (tab) {
                NagiTab.JOYOSE -> {
                    val joyose = safeProbe("Joyose probe failed") { JoyoseOptimizerEngine.probeJoyoseStatus(app, priv.hasRoot) }
                        .getOrElse { exc -> JoyoseStatusSnapshot(lastError = exc.message ?: "Joyose probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                    if (refreshGen.get() == myGen) _state.update { it.copy(joyose = joyose, loading = false) }
                }
                NagiTab.POWER -> coroutineScope {
                    val pkD = async {
                        safeProbe("PowerKeeper probe failed") { HyperOsSuiteEngine.probePowerKeeper(app, priv.hasRoot) }
                            .getOrElse { exc -> HyperOsPowerKeeperStatus(lastError = exc.message ?: "PowerKeeper probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                    }
                    val coolD = async {
                        safeProbe("Cool-down probe failed") { HyperOsSuiteEngine.probeHyperOsCoolDown(app, priv.hasRoot) }
                            .getOrElse { exc -> HyperOsCoolDownStatus(lastError = exc.message ?: "Cool-down probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                    }
                    val pk = pkD.await()
                    val cool = coolD.await()
                    if (refreshGen.get() == myGen) _state.update { it.copy(powerKeeper = pk, coolDown = cool, loading = false) }
                }
                NagiTab.DAEMON -> coroutineScope {
                    val daemonD = async {
                        safeProbe("Daemon probe failed") { HyperOsSuiteEngine.probeSystemDaemon(app, priv.hasRoot) }
                            .getOrElse { exc -> HyperOsDaemonStatus(lastError = exc.message ?: "Daemon probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                    }
                    val scD = async {
                        safeProbe("Security Center probe failed") { HyperOsSuiteEngine.probeSecurityCenter(app, priv.hasRoot) }
                            .getOrElse { exc -> HyperOsSecurityCenterStatus(lastError = exc.message ?: "Security Center probe failed.", loaded = true, rootProbed = priv.hasRoot) }
                    }
                    val daemon = daemonD.await()
                    val sc = scD.await()
                    if (refreshGen.get() == myGen) _state.update { it.copy(daemon = daemon, securityCenter = sc, loading = false) }
                }
                NagiTab.ADS -> {
                    val msa = safeProbe("MSA probe failed") { HyperOsSuiteEngine.probeXiaomiMsaStatus(app, priv.hasShell, priv.hasRoot) }
                        .getOrElse { exc -> XiaomiMsaAdBlockStatus(lastError = exc.message ?: "Ad package probe failed.", loaded = true, shellProbed = priv.hasShell, rootProbed = priv.hasRoot) }
                    if (refreshGen.get() == myGen) _state.update { it.copy(msa = msa, loading = false) }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (refreshGen.get() == myGen) _state.update { it.copy(loading = false) }
        }
    }

    private suspend inline fun <T> safeProbe(fallbackMsg: String, block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(t.message?.takeIf { it.isNotBlank() } ?: fallbackMsg, t))
        }

    private fun runAction(
        tab: NagiTab,
        requireRoot: Boolean = true,
        block: suspend (Application) -> Pair<Boolean, String>,
    ) {
        val priv = _state.value.privilege
        if (_state.value.busy) return
        if (requireRoot && !priv.hasRoot) {
            report("Root access is required for this action.", isError = true)
            return
        }
        if (!requireRoot && !priv.hasShell) {
            report("Root or Shizuku is required for this action.", isError = true)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, banner = "") }
            try {
                val (ok, msg) = block(getApplication())
                val finalMsg = msg.trim().ifBlank { if (ok) "Done." else "Action failed." }
                report(finalMsg, isError = !ok)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                report(t.message?.takeIf { it.isNotBlank() } ?: "Action failed.", isError = true)
            } finally {
                _state.update { it.copy(busy = false) }
                refreshTabSlice(tab)
            }
        }
    }

    private fun report(message: String, isError: Boolean) {
        val clean = message.trim().ifBlank { if (isError) "Action failed." else "Done." }
        _state.update {
            val nextTotal = it.logTotalCount + 1
            it.copy(
                banner = clean,
                isBannerError = isError,
                logLines = (it.logLines + clean).takeLast(MAX_LOG_LINES),
                logTotalCount = nextTotal,
            )
        }
    }

    fun clearLog() {
        _state.update { it.copy(logLines = emptyList(), logTotalCount = 0, banner = "") }
    }

    // Joyose actions
    fun applyJoyosePreset(preset: JoyosePreset) = runAction(NagiTab.JOYOSE) { app ->
        JoyoseOptimizerEngine.applyPreset(
            context = app,
            preset = preset,
            keepReadOnlyLock = _state.value.joyose.dbReadOnlyLocked,
        )
    }

    fun setJoyoseSyncLocked(lock: Boolean) = runAction(NagiTab.JOYOSE) {
        JoyoseOptimizerEngine.setCloudSyncComponentsLocked(lock)
    }

    fun setJoyoseDbReadOnly(lock: Boolean) = runAction(NagiTab.JOYOSE) { app ->
        JoyoseOptimizerEngine.setDbReadOnlyLocked(lock, app)
    }

    fun restoreJoyoseStock() = runAction(NagiTab.JOYOSE) { app ->
        JoyoseOptimizerEngine.restoreStockBackupAndUnlock(app)
    }

    // PowerKeeper & Cool-Down actions
    fun applyPowerKeeperPreset(preset: HyperOsPowerKeeperPreset) = runAction(NagiTab.POWER) {
        HyperOsSuiteEngine.applyPowerKeeperPreset(preset)
    }

    fun clearPowerKeeperDfps() = runAction(NagiTab.POWER) {
        HyperOsSuiteEngine.clearPowerKeeperDfpsCache()
    }

    fun applySafeCoolDown() = runAction(NagiTab.POWER) { app ->
        HyperOsSuiteEngine.applySafeHyperOsCoolDown(app)
    }

    fun restoreAllCoolDown() = runAction(NagiTab.POWER) { app ->
        HyperOsSuiteEngine.restoreAllHyperOsCoolDown(app)
    }

    fun setLogcatSilenced(silence: Boolean) = runAction(NagiTab.POWER) {
        HyperOsSuiteEngine.setHyperOsLogcatSilenced(silence)
    }

    fun setTelemetryFrozen(freeze: Boolean) = runAction(NagiTab.POWER) { app ->
        HyperOsSuiteEngine.setHyperOsTelemetryFrozen(app, freeze)
    }

    fun setKernelCoolDown(enable: Boolean) = runAction(NagiTab.POWER) { app ->
        HyperOsSuiteEngine.setHyperOsKernelCoolDown(app, enable)
    }

    fun setInterconnectFrozen(freeze: Boolean) = runAction(NagiTab.POWER) {
        HyperOsSuiteEngine.setHyperOsInterconnectFrozen(freeze)
    }

    fun setTelemetryBootEnabled(enabled: Boolean) {
        HyperOsSuiteEngine.setTelemetryCoolDownBootEnabled(getApplication(), enabled)
        _state.update { it.copy(coolDown = it.coolDown.copy(telemetryBootEnabled = enabled)) }
        report(
            if (enabled) "Telemetry cool-down will reapply on boot." else "Telemetry boot reapply disabled.",
            isError = false,
        )
    }

    fun setKernelBootEnabled(enabled: Boolean) {
        HyperOsSuiteEngine.setKernelCoolDownBootEnabled(getApplication(), enabled)
        _state.update { it.copy(coolDown = it.coolDown.copy(kernelBootEnabled = enabled)) }
        report(
            if (enabled) "ZRAM/WALT cool-down will reapply on boot." else "ZRAM/WALT boot reapply disabled.",
            isError = false,
        )
    }

    // System Daemon & Security Center actions
    fun setDaemonSilenced(silence: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSystemDaemonTelemetrySilenced(silence)
    }

    fun clearMqsLogs() = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.clearMqsDumpLogs()
    }

    fun setSecurityTelemetrySilenced(silence: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSecurityCenterTelemetrySilenced(silence)
    }

    fun setSecurityBeautyDisabled(disable: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSecurityCenterBeautyDisabled(disable)
    }

    fun setSecurityGpuTuner(enable: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSecurityCenterGpuTuner(enable)
    }

    fun setSecurityWildModeTile(enable: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSecurityCenterWildModeTile(enable)
    }

    fun setSecurityVisionEnhance(enable: Boolean) = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.setSecurityCenterVisionEnhance(enable)
    }

    fun restoreSecurityCenterStock() = runAction(NagiTab.DAEMON) {
        HyperOsSuiteEngine.restoreSecurityCenterStock()
    }

    // MSA Ad Blocker actions
    fun setAdPackageEnabled(pkg: String, enable: Boolean) = runAction(NagiTab.ADS, requireRoot = false) {
        HyperOsSuiteEngine.setSingleXiaomiAdPackageEnabled(pkg, enable, _state.value.privilege.hasRoot)
    }

    fun blockAllAds() = runAction(NagiTab.ADS, requireRoot = false) {
        val installed = _state.value.msa.packages.filter { it.installed }.map { it.packageName }
        HyperOsSuiteEngine.blockAllXiaomiAds(installed, _state.value.privilege.hasRoot)
    }

    fun restoreAllAds() = runAction(NagiTab.ADS, requireRoot = false) {
        val msa = _state.value.msa
        val installed = msa.packages.filter { it.installed }.map { it.packageName }
        val adGuardActive = isAdGuardActive(msa.privateDnsMode, msa.privateDnsHost)
        val hasSavedDns = prefs.contains(KEY_SAVED_DNS_MODE)
        val priorMode = prefs.getString(KEY_SAVED_DNS_MODE, "").orEmpty()
        val priorHost = prefs.getString(KEY_SAVED_DNS_HOST, "").orEmpty()
        val shouldRestoreDns = adGuardActive || hasSavedDns
        val (rc, msg) = HyperOsSuiteEngine.restoreAllXiaomiAds(
            installedAdPackages = installed,
            hasRoot = _state.value.privilege.hasRoot,
            restorePrivateDns = shouldRestoreDns,
            priorDnsMode = priorMode,
            priorDnsHost = priorHost,
        )
        if (rc == 0 && shouldRestoreDns) clearSavedDns()
        (rc == 0) to msg
    }

    fun setAdGuardDns(enable: Boolean) = runAction(NagiTab.ADS, requireRoot = false) {
        if (enable) {
            if (!prefs.contains(KEY_SAVED_DNS_MODE)) {
                val (probeRc, probeLines) = withContext(Dispatchers.IO) {
                    ShellRunner.runShellCaptureChecked(
                        "echo \"NAGI_DNS_MODE=\$(settings get global private_dns_mode 2>/dev/null)\"; echo \"NAGI_DNS_HOST=\$(settings get global private_dns_specifier 2>/dev/null)\"",
                        timeoutSeconds = 6L,
                    )
                }
                if (probeRc == 0) {
                    val liveMode = probeLines.firstOrNull { it.startsWith("NAGI_DNS_MODE=") }
                        ?.substringAfter('=').orEmpty().trim().takeIf { it != "null" }.orEmpty()
                    val liveHost = probeLines.firstOrNull { it.startsWith("NAGI_DNS_HOST=") }
                        ?.substringAfter('=').orEmpty().trim().takeIf { it != "null" }.orEmpty()
                    if (!isAdGuardActive(liveMode, liveHost)) {
                        prefs.edit()
                            .putString(KEY_SAVED_DNS_MODE, liveMode)
                            .putString(KEY_SAVED_DNS_HOST, liveHost)
                            .apply()
                    }
                } else {
                    return@runAction false to "Could not read current Private DNS setting (exit $probeRc)."
                }
            }
            val (rc, msg) = HyperOsSuiteEngine.setAdGuardPrivateDns(enable = true)
            (rc == 0) to msg
        } else {
            val priorMode = prefs.getString(KEY_SAVED_DNS_MODE, "").orEmpty()
            val priorHost = prefs.getString(KEY_SAVED_DNS_HOST, "").orEmpty()
            val (rc, msg) = HyperOsSuiteEngine.setAdGuardPrivateDns(
                enable = false,
                priorDnsMode = priorMode,
                priorDnsHost = priorHost,
            )
            if (rc == 0) clearSavedDns()
            (rc == 0) to msg
        }
    }

    private fun clearSavedDns() {
        prefs.edit()
            .remove(KEY_SAVED_DNS_MODE)
            .remove(KEY_SAVED_DNS_HOST)
            .apply()
    }

    companion object {
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_THEME_PREF = "theme_pref"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_LEGACY_DARK_THEME = "dark_theme"
        private const val KEY_SAVED_DNS_MODE = "saved_private_dns_mode"
        private const val KEY_SAVED_DNS_HOST = "saved_private_dns_host"
        private const val MAX_LOG_LINES = 60

        fun isAdGuardActive(mode: String, host: String): Boolean =
            mode.equals("hostname", ignoreCase = true) &&
                host.equals(HyperOsSuiteEngine.ADGUARD_DNS_HOST, ignoreCase = true)
    }
}
