package com.dev.nagi.data.hyperos

import androidx.compose.runtime.Immutable

enum class JoyosePreset(
    val id: String,
    val label: String,
    val tagline: String,
    val changesSummary: String,
    val cautionNote: String,
) {
    SMOOTH_DAILY(
        id = "smooth_daily",
        label = "Smooth Daily (Relaxed Thermal)",
        tagline = "Relaxes early 38/40 C FPS drops to 44/47 C and disables auto resolution downscale.",
        changesSummary = "Patches live cloud DB in-place: dynamic_fps -> 10:120,44:90,47:60, dynamic_fps_M -> 10:120,43:90,46.5:60, scale_app_enable=false, version=2099123199. Keeps cloud game lists and migt entries.",
        cautionNote = "Balanced temperature and smoothness. Disable cpuset_enable if running another affinity tool.",
    ),
    GAMING_UNLOCK(
        id = "gaming_unlock",
        label = "Gaming Unlock (No FPS Cap)",
        tagline = "Removes Joyose thermal FPS cap (120Hz lock) and resolution downscaling.",
        changesSummary = "Patches live cloud DB in-place: sets all detected dynamic_fps curves to 10:120, scale_app_enable=false, version=2099123199 while keeping Game Turbo hooks intact.",
        cautionNote = "Higher sustained heat during long sessions. Pair with an external cooler or bypass charging.",
    ),
    DISABLE_BOOSTER(
        id = "disable_booster",
        label = "Disable Booster",
        tagline = "Silences Joyose CPU, cpuset, and FPS limiters without disabling the Joyose APK.",
        changesSummary = "Patches live cloud DB in-place: cloud_config enable=0, booster_enable=false, cpuset_enable=false, tuner_enable=false, scale_app_enable=false, version=2099123199.",
        cautionNote = "Useful alongside external governors or schedulers. Joyose APK stays enabled for Game Turbo UI.",
    ),
    WIPE_BOOSTER_ROW(
        id = "wipe_booster_row",
        label = "Wipe booster_config Row",
        tagline = "Removes the booster_config row while keeping other cloud_config rows intact.",
        changesSummary = "Deletes only the booster_config entry from teg_config.db. Pair with Lock Auto-Sync so Xiaomi cloud does not re-download it automatically.",
        cautionNote = "Use Restore Stock Backup or Unlock Sync to fetch the Xiaomi cloud config again.",
    ),
}

enum class JoyoseDetectedMode(val label: String) {
    NOT_INSTALLED("Not Installed"),
    DB_UNINITIALIZED("Awaiting Initial Cloud Sync"),
    WIPED("Cleaned (No booster_config)"),
    BOOSTER_DISABLED("Booster Disabled"),
    GAMING_UNLOCKED("Gaming FPS Unlocked"),
    SMOOTH_DAILY("Smooth Daily (Relaxed)"),
    STOCK_THROTTLED("Stock Cloud (Throttled)"),
    CUSTOM("Custom Live Config"),
}

@Immutable
data class JoyoseConfigRow(
    val id: Long = 0L,
    val configName: String = "",
    val groupName: String = "",
    val enabled: Boolean = true,
    val version: Long = 0L,
    val paramsSizeBytes: Int = 0,
    val hasDynamicFps: Boolean = false,
)

@Immutable
data class JoyoseBoosterSummary(
    val rowPresent: Boolean = false,
    val rowEnabled: Boolean = false,
    val version: Long = 0L,
    val boosterEnable: Boolean? = null,
    val cpusetEnable: Boolean? = null,
    val tunerEnable: Boolean? = null,
    val scaleAppEnable: Boolean? = null,
    val dynamicFps: String = "",
    val dynamicFpsM: String = "",
    val detectedDynamicFpsKeys: Map<String, String> = emptyMap(),
    val trackedGamesCount: Int = 0,
)

@Immutable
data class JoyoseCustomPatch(
    val rowEnabled: Boolean = true,
    val boosterEnable: Boolean? = null,
    val cpusetEnable: Boolean? = null,
    val tunerEnable: Boolean? = null,
    val scaleAppEnable: Boolean? = null,
    val dynamicFps: String? = null,
    val dynamicFpsM: String? = null,
    val patchAllDynamicFpsCurves: Boolean = false,
    val bumpVersion: Boolean = true,
)

@Immutable
data class JoyoseEngineAdvice(
    val recommendedPreset: JoyosePreset? = null,
    val message: String = "",
    val isConflictWarning: Boolean = false,
)

@Immutable
data class JoyoseStatusSnapshot(
    val installed: Boolean = false,
    val versionName: String = "",
    val versionCode: Long = 0L,
    val dbExists: Boolean = false,
    val dbPath: String = "",
    val dbSizeBytes: Long = 0L,
    val dbReadOnlyLocked: Boolean = false,
    val backupExists: Boolean = false,
    val cloudReceiverDisabled: Boolean = false,
    val jobServiceDisabled: Boolean = false,
    val rows: List<JoyoseConfigRow> = emptyList(),
    val booster: JoyoseBoosterSummary = JoyoseBoosterSummary(),
    val detectedMode: JoyoseDetectedMode = JoyoseDetectedMode.NOT_INSTALLED,
    val lastError: String = "",
    val loaded: Boolean = false,
    val rootProbed: Boolean = false,
    val dbSourceLabel: String = "",
) {
    val isSyncComponentLocked: Boolean
        get() = cloudReceiverDisabled && jobServiceDisabled
    val hasAnySyncComponentLocked: Boolean
        get() = cloudReceiverDisabled || jobServiceDisabled
}

enum class HyperOsPowerKeeperMode(val label: String) {
    NOT_INSTALLED("Not Installed"),
    STOCK("Stock (Default)"),
    COOL_CLEAN("Cool & Clean"),
    GAMING_UNLOCKED("Gaming / 120Hz"),
    CUSTOM("Custom"),
}

enum class HyperOsPowerKeeperPreset(
    val label: String,
    val subtitle: String,
) {
    COOL_CLEAN(
        label = "Cool & Clean",
        subtitle = "Disables PowerKeeper loggers, thermal traces, and cloud push. Keeps Battery Settings and charging active.",
    ),
    GAMING_UNLOCKED(
        label = "Gaming / Unlock 120Hz",
        subtitle = "Cool & Clean plus disables PowerChecker and Greenify killer to prevent 60Hz drops and background kills.",
    ),
    RESTORE_STOCK(
        label = "Restore Stock",
        subtitle = "Re-enables all PowerKeeper components and default logging properties.",
    ),
}

@Immutable
data class HyperOsPowerKeeperStatus(
    val installed: Boolean = false,
    val versionName: String = "",
    val telemetryDisabledCount: Int = 0,
    val telemetryTotalCount: Int = 6,
    val killerDisabledCount: Int = 0,
    val killerTotalCount: Int = 2,
    val loggingPropsSilenced: Boolean = false,
    val mode: HyperOsPowerKeeperMode = HyperOsPowerKeeperMode.NOT_INSTALLED,
    val lastError: String = "",
    val loaded: Boolean = false,
    val rootProbed: Boolean = false,
)

enum class HyperOsDaemonMode(val label: String) {
    NOT_INSTALLED("Not Installed"),
    STOCK("Stock (Default)"),
    TELEMETRY_SILENCED("Cool-Down Active"),
    PARTIAL("Partial"),
}

@Immutable
data class HyperOsDaemonStatus(
    val installed: Boolean = false,
    val versionName: String = "",
    val telemetryDisabledCount: Int = 0,
    val telemetryTotalCount: Int = 2,
    val uploadLogDisabled: Boolean = false,
    val mqsDumpSizeBytes: Long = 0L,
    val mode: HyperOsDaemonMode = HyperOsDaemonMode.NOT_INSTALLED,
    val lastError: String = "",
    val loaded: Boolean = false,
    val rootProbed: Boolean = false,
)

@Immutable
data class HyperOsCoolDownStatus(
    val logcatSilencedCount: Int = 0,
    val logcatTotalCount: Int = 13,
    val telemetryDisabledCount: Int = 0,
    val telemetryInstalledCount: Int = 0,
    val misightNativeRunning: Boolean = false,
    val misightPropDisabled: Boolean = false,
    val telemetryBootEnabled: Boolean = false,
    val interconnectDisabledCount: Int = 0,
    val interconnectInstalledCount: Int = 0,
    val pageCluster: Int = -1,
    val waltCoolActive: Boolean = false,
    val waltAvailable: Boolean = false,
    val stockBackupExists: Boolean = false,
    val kernelBootEnabled: Boolean = false,
    val loaded: Boolean = false,
    val rootProbed: Boolean = false,
) {
    val isLogcatSilenced: Boolean
        get() = logcatSilencedCount >= logcatTotalCount && logcatTotalCount > 0
    val isTelemetryFrozen: Boolean
        get() = telemetryInstalledCount > 0 && telemetryDisabledCount >= telemetryInstalledCount && !misightNativeRunning
    val isInterconnectFrozen: Boolean
        get() = interconnectInstalledCount > 0 && interconnectDisabledCount >= interconnectInstalledCount
    val isKernelCoolActive: Boolean
        get() = pageCluster == 0 && (!waltAvailable || waltCoolActive)
    val hasAnyOverrideActive: Boolean
        get() = logcatSilencedCount > 0 || telemetryDisabledCount > 0 || interconnectDisabledCount > 0 ||
            misightPropDisabled || telemetryBootEnabled ||
            (pageCluster == 0 && stockBackupExists) || waltCoolActive || kernelBootEnabled
}

@Immutable
data class HyperOsSecurityCenterStatus(
    val installed: Boolean = false,
    val versionName: String = "",
    val telemetryDisabledCount: Int = 0,
    val telemetryTotalCount: Int = 10,
    val passportAdDisabled: Boolean = false,
    val beautyServiceDisabled: Boolean = false,
    val gpuTunerEnabled: Boolean = false,
    val wildModeTileEnabled: Boolean = false,
    val visionEnhanceDefaultEnabled: Boolean = false,
    val kuroAutoStartAllowed: Boolean = false,
    val kuroBgStartAllowed: Boolean = false,
    val loaded: Boolean = false,
    val rootProbed: Boolean = false,
) {
    val isTelemetrySilenced: Boolean
        get() = installed && telemetryTotalCount > 0 && telemetryDisabledCount >= telemetryTotalCount && passportAdDisabled
    val hasAnyOverrideActive: Boolean
        get() = telemetryDisabledCount > 0 || passportAdDisabled || beautyServiceDisabled ||
            wildModeTileEnabled || visionEnhanceDefaultEnabled
}

@Immutable
data class XiaomiAdPackageState(
    val packageName: String,
    val label: String,
    val description: String,
    val installed: Boolean = false,
    val enabled: Boolean = false,
)

@Immutable
data class XiaomiMsaAdBlockStatus(
    val packages: List<XiaomiAdPackageState> = emptyList(),
    val msaComponentsDisabled: Int = 0,
    val msaComponentsTotal: Int = 12,
    val personalizedAdDisabled: Boolean = false,
    val uploadLogDisabled: Boolean = false,
    val privateDnsMode: String = "",
    val privateDnsHost: String = "",
    val loaded: Boolean = false,
    val shellProbed: Boolean = false,
    val rootProbed: Boolean = false,
    val privateDnsManagedByKuro: Boolean = false,
    val lastError: String = "",
) {
    val installedAdPackagesCount: Int
        get() = packages.count { it.installed }
    val disabledAdPackagesCount: Int
        get() = packages.count { it.installed && !it.enabled }
}
