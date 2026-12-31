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
import com.dev.nagi.data.hyperos.XiaomiMsaAdBlockStatus
import com.dev.nagi.data.shell.PrivilegeMode
import com.dev.nagi.data.shell.ShellRunner
import com.dev.nagi.data.shell.ShizukuBridge
import com.dev.nagi.data.shell.ShizukuStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class NagiTab(val label: String) {
    JOYOSE("Joyose"),
    POWER("Power"),
    DAEMON("Daemon"),
    ADS("Ads"),
}

data class NagiUiState(
    val activeTab: NagiTab = NagiTab.JOYOSE,
    val privilege: PrivilegeMode = PrivilegeMode.NONE,
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val checkingAccess: Boolean = true,
    val darkTheme: Boolean? = null,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val banner: String = "",
    val isBannerError: Boolean = false,
    val logLines: List<String> = emptyList(),
    val joyose: JoyoseStatusSnapshot = JoyoseStatusSnapshot(),
    val powerKeeper: HyperOsPowerKeeperStatus = HyperOsPowerKeeperStatus(),
    val coolDown: HyperOsCoolDownStatus = HyperOsCoolDownStatus(),
    val daemon: HyperOsDaemonStatus = HyperOsDaemonStatus(),
    val securityCenter: HyperOsSecurityCenterStatus = HyperOsSecurityCenterStatus(),
    val msa: XiaomiMsaAdBlockStatus = XiaomiMsaAdBlockStatus(),
)

class NagiViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        NagiUiState(
            darkTheme = if (prefs.contains(KEY_DARK_THEME)) prefs.getBoolean(KEY_DARK_THEME, true) else null,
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
        super.onCleared()
    }

    fun selectTab(tab: NagiTab) {
        _state.update { it.copy(activeTab = tab) }
    }

    fun toggleTheme(currentlyDark: Boolean) {
        val next = !currentlyDark
        prefs.edit().putBoolean(KEY_DARK_THEME, next).apply()
        _state.update { it.copy(darkTheme = next) }
    }

    fun requestShizukuPermission() {
        if (!ShizukuBridge.requestPermission()) {
            report("Open Shizuku and start the service first.", isError = true)
        }
    }

    fun refreshAll(forceRootProbe: Boolean = true) {
        viewModelScope.launch {
            _state.update { it.copy(checkingAccess = true, loading = true) }
            val app = getApplication<Application>()
            val (priv, shz) = withContext(Dispatchers.IO) {
                ShellRunner.detectPrivilegeMode(forceRootProbe = forceRootProbe) to ShizukuBridge.status.value
            }
            val joyoseD = async { JoyoseOptimizerEngine.probeJoyoseStatus(app, priv.hasRoot) }
            val pkD = async { HyperOsSuiteEngine.probePowerKeeper(app, priv.hasRoot) }
            val coolD = async { HyperOsSuiteEngine.probeHyperOsCoolDown(app, priv.hasRoot) }
            val daemonD = async { HyperOsSuiteEngine.probeSystemDaemon(app, priv.hasRoot) }
            val scD = async { HyperOsSuiteEngine.probeSecurityCenter(app, priv.hasRoot) }
            val msaD = async { HyperOsSuiteEngine.probeXiaomiMsaStatus(app, priv.hasShell, priv.hasRoot) }

            _state.update {
                it.copy(
                    privilege = priv,
                    shizukuStatus = shz,
                    checkingAccess = false,
                    loading = false,
                    joyose = joyoseD.await(),
                    powerKeeper = pkD.await(),
                    coolDown = coolD.await(),
                    daemon = daemonD.await(),
                    securityCenter = scD.await(),
                    msa = msaD.await(),
                )
            }
        }
    }

    private fun runAction(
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
                report(msg, isError = !ok)
            } catch (t: Throwable) {
                report(t.message ?: "Action failed.", isError = true)
            } finally {
                _state.update { it.copy(busy = false) }
                refreshAll(forceRootProbe = false)
            }
        }
    }

    private fun report(message: String, isError: Boolean) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        _state.update {
            it.copy(
                banner = clean,
                isBannerError = isError,
                logLines = (it.logLines + clean).takeLast(50),
            )
        }
    }

    fun clearLog() {
        _state.update { it.copy(logLines = emptyList(), banner = "") }
    }

    // Joyose actions
    fun applyJoyosePreset(preset: JoyosePreset) = runAction { app ->
        JoyoseOptimizerEngine.applyPreset(
            context = app,
            preset = preset,
            asoulActive = false,
            keepReadOnlyLock = _state.value.joyose.dbReadOnlyLocked,
        )
    }

    fun setJoyoseSyncLocked(lock: Boolean) = runAction {
        JoyoseOptimizerEngine.setCloudSyncComponentsLocked(lock)
    }

    fun setJoyoseDbReadOnly(lock: Boolean) = runAction { app ->
        JoyoseOptimizerEngine.setDbReadOnlyLocked(lock, app)
    }

    fun restoreJoyoseStock() = runAction {
        JoyoseOptimizerEngine.restoreStockBackupAndUnlock()
    }

    // PowerKeeper & Cool-Down actions
    fun applyPowerKeeperPreset(preset: HyperOsPowerKeeperPreset) = runAction {
        HyperOsSuiteEngine.applyPowerKeeperPreset(preset)
    }

    fun clearPowerKeeperDfps() = runAction {
        HyperOsSuiteEngine.clearPowerKeeperDfpsCache()
    }

    fun applySafeCoolDown() = runAction { app ->
        HyperOsSuiteEngine.applySafeHyperOsCoolDown(app)
    }

    fun restoreAllCoolDown() = runAction { app ->
        HyperOsSuiteEngine.restoreAllHyperOsCoolDown(app)
    }

    fun setLogcatSilenced(silence: Boolean) = runAction {
        HyperOsSuiteEngine.setHyperOsLogcatSilenced(silence)
    }

    fun setTelemetryFrozen(freeze: Boolean) = runAction { app ->
        HyperOsSuiteEngine.setHyperOsTelemetryFrozen(app, freeze)
    }

    fun setKernelCoolDown(enable: Boolean) = runAction { app ->
        HyperOsSuiteEngine.setHyperOsKernelCoolDown(app, enable)
    }

    fun setInterconnectFrozen(freeze: Boolean) = runAction {
        HyperOsSuiteEngine.setHyperOsInterconnectFrozen(freeze)
    }

    // System Daemon & Security Center actions
    fun setDaemonSilenced(silence: Boolean) = runAction {
        HyperOsSuiteEngine.setSystemDaemonTelemetrySilenced(silence)
    }

    fun clearMqsLogs() = runAction {
        HyperOsSuiteEngine.clearMqsDumpLogs()
    }

    fun setSecurityTelemetrySilenced(silence: Boolean) = runAction {
        HyperOsSuiteEngine.setSecurityCenterTelemetrySilenced(silence)
    }

    fun setSecurityBeautyDisabled(disable: Boolean) = runAction {
        HyperOsSuiteEngine.setSecurityCenterBeautyDisabled(disable)
    }

    fun setSecurityGpuTuner(enable: Boolean) = runAction {
        HyperOsSuiteEngine.setSecurityCenterGpuTuner(enable)
    }

    fun setSecurityWildModeTile(enable: Boolean) = runAction {
        HyperOsSuiteEngine.setSecurityCenterWildModeTile(enable)
    }

    fun setSecurityVisionEnhance(enable: Boolean) = runAction {
        HyperOsSuiteEngine.setSecurityCenterVisionEnhance(enable)
    }

    fun restoreSecurityCenterStock() = runAction {
        HyperOsSuiteEngine.restoreSecurityCenterStock()
    }

    // MSA Ad Blocker actions
    fun setAdPackageEnabled(pkg: String, enable: Boolean) = runAction(requireRoot = false) {
        HyperOsSuiteEngine.setSingleXiaomiAdPackageEnabled(pkg, enable, _state.value.privilege.hasRoot)
    }

    fun blockAllAds() = runAction(requireRoot = false) {
        val installed = _state.value.msa.packages.filter { it.installed }.map { it.packageName }
        HyperOsSuiteEngine.blockAllXiaomiAds(installed, _state.value.privilege.hasRoot)
    }

    fun restoreAllAds() = runAction(requireRoot = false) {
        val installed = _state.value.msa.packages.filter { it.installed }.map { it.packageName }
        val (rc, msg) = HyperOsSuiteEngine.restoreAllXiaomiAds(installed, _state.value.privilege.hasRoot)
        (rc == 0) to msg
    }

    fun setAdGuardDns(enable: Boolean) = runAction(requireRoot = false) {
        val (rc, msg) = HyperOsSuiteEngine.setAdGuardPrivateDns(enable)
        (rc == 0) to msg
    }

    private companion object {
        const val PREFS_NAME = "nagi_prefs"
        const val KEY_DARK_THEME = "dark_theme"
    }
}
