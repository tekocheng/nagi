package com.dev.nagi.data.hyperos

import com.dev.nagi.data.shell.ShellRunner

import android.content.Context
import android.content.pm.PackageManager
import com.dev.nagi.data.hyperos.HyperOsCoolDownStatus
import com.dev.nagi.data.hyperos.HyperOsDaemonMode
import com.dev.nagi.data.hyperos.HyperOsDaemonStatus
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperMode
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperPreset
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperStatus
import com.dev.nagi.data.hyperos.HyperOsSecurityCenterStatus
import com.dev.nagi.data.hyperos.XiaomiAdPackageState
import com.dev.nagi.data.hyperos.XiaomiMsaAdBlockStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Surgical HyperOS / Xiaomi Optimizer & MSA Ad-Blocker Engine.
 *
 * Reverse-engineered directly from HyperOS System Daemon (`com.miui.daemon`),
 * PowerKeeper v4.2 (`com.miui.powerkeeper`), and MSA Global (`com.miui.msa.global`):
 * - NEVER disables `com.miui.daemon` or `com.miui.powerkeeper` packages as a whole so
 *   core `MiuiPerfService`, `SysoptService`, `ThermalService`, and Battery Settings stay 100% safe.
 * - Surgically disables ONLY telemetry/dump/cloud-push/killer components & verbose logging props,
 *   with guaranteed 1-tap Restore Stock.
 * - Xiaomi MSA Ad Blocker operates via Root OR Shizuku (revokes ad/telemetry flags, disables
 *   safe ad packages `msa.global`/`systemAdSolution`/`analytics`, clears cached local ads, and
 *   optionally configures Private DNS AdGuard without modifying read-only `/system/etc/hosts`).
 */
object HyperOsSuiteEngine {
    const val POWERKEEPER_PKG = "com.miui.powerkeeper"
    const val SYSTEM_DAEMON_PKG = "com.miui.daemon"
    const val MSA_GLOBAL_PKG = "com.miui.msa.global"
    const val MSA_CN_PKG = "com.miui.systemAdSolution"
    const val ANALYTICS_PKG = "com.miui.analytics"
    const val ADGUARD_DNS_HOST = "dns.adguard-dns.com"
    const val COOLDOWN_STOCK_BACKUP_FILE = "/data/adb/nagi/hyperos_cooldown_stock.env"
    const val PREFS_NAME = "nagi_prefs"
    const val KEY_COOLDOWN_KERNEL_BOOT = "hyperos_cooldown_kernel_boot"
    const val KEY_COOLDOWN_TELEMETRY_BOOT = "hyperos_cooldown_telemetry_boot"
    // Excluded from default freeze because HyperOS SecurityCenter depends on it for APK verification.
    const val LEGACY_GUARD_PROVIDER_PKG = "com.miui.guardprovider"

    val HYPEROS_NOISY_LOG_TAGS = listOf(
        "SDM",
        "SDM-histogram",
        "libsensor-displayalgo",
        "MiStcImpl",
        "libsensor-parseRGB",
        "libsensor-ssccalapi",
        "libcitsensorservice@2.0-impl",
        "vendor.xiaomi.sensor.citsensorservice@2.0-service",
        "MIUIInput",
        "MiuiStatusIconContainer",
        "ControlCenterHeaderExpandController",
        "MiuiTcpSocketTracker",
        "misight",
    )

    val HYPEROS_TELEMETRY_BLOAT_PKGS = listOf(
        "com.miui.misightservice",
        "com.miui.analytics",
        "com.miui.miservice",
        "com.xiaomi.mircs",
    )

    val HYPEROS_INTERCONNECT_AI_PKGS = listOf(
        "com.xiaomi.mi_connect_service",
        "com.xiaomi.mirror",
        "com.milink.service",
        "com.xiaomi.aicr",
    )

    val HYPEROS_NATIVE_TELEMETRY_SERVICES = listOf(
        "misight",
        "vendor.mi_misight",
    )

    const val SECURITY_CENTER_PKG = "com.miui.securitycenter"
    const val SECURITY_CENTER_BEAUTY_COMPONENT = "$SECURITY_CENTER_PKG/com.miui.gamebooster.beauty.BeautyService"
    const val SECURITY_CENTER_WILD_TILE_COMPONENT = "$SECURITY_CENTER_PKG/com.miui.powercenter.powersaver.PerformanceWildModeTileService"

    val SECURITY_CENTER_TELEMETRY_COMPONENTS = listOf(
        "$SECURITY_CENTER_PKG/io.appmetrica.analytics.internal.AppMetricaService",
        "$SECURITY_CENTER_PKG/com.miui.analytics.RemoteAnalyticsReceiver",
        "$SECURITY_CENTER_PKG/com.miui.push.service.SecFirebaseMessagingService",
        "$SECURITY_CENTER_PKG/com.google.firebase.iid.FirebaseInstanceIdReceiver",
        "$SECURITY_CENTER_PKG/com.xiaomi.push.service.XMPushService",
        "$SECURITY_CENTER_PKG/com.xiaomi.push.service.XMJobService",
        "$SECURITY_CENTER_PKG/com.xiaomi.push.service.receivers.PingReceiver",
        "$SECURITY_CENTER_PKG/com.xiaomi.mipush.sdk.PushMessageHandler",
        "$SECURITY_CENTER_PKG/com.xiaomi.mipush.sdk.MessageHandleService",
        "$SECURITY_CENTER_PKG/com.miui.networkassistant.service.TcSmsReportService",
    )

    private val COOLDOWN_ALLOWED_BLOAT_PKGS = (HYPEROS_TELEMETRY_BLOAT_PKGS + HYPEROS_INTERCONNECT_AI_PKGS + LEGACY_GUARD_PROVIDER_PKG).toSet()

    // MiuiPerfService.startJobScheduler() and MQSService.scheduleJobs() have no try/catch on HyperOS 3;
    // disabling any of these JobServices triggers an uncaught IllegalArgumentException crash loop.
    val DAEMON_STARTUP_JOB_COMPONENTS = listOf(
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.cloudcontrol.CloudControlSyncService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.AtraceDumpService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.GraphicDumpService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.FreeFragDumpService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.MeminfoService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.IonService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.DefragService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.statistics.services.UftService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.mqsas.jobs.EventUploadService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.mqsas.jobs.FileUploadService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.mqsas.jobs.HeartBeatUploadService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.mqsas.jobs.BackgroundWorkService",
    )

    val POWERKEEPER_TELEMETRY_COMPONENTS = listOf(
        "$POWERKEEPER_PKG/com.miui.powerkeeper.logsystem.LogSystemService",
        "$POWERKEEPER_PKG/com.miui.powerkeeper.unionpower.traceextension.TraceExtensionService",
        "$POWERKEEPER_PKG/com.miui.powerkeeper.feedbackcontrol.FeedbackControlService",
        "$POWERKEEPER_PKG/com.xiaomi.push.service.XMPushService",
        "$POWERKEEPER_PKG/com.xiaomi.push.service.XMJobService",
        "$POWERKEEPER_PKG/com.xiaomi.push.service.receivers.PingReceiver",
    )

    val POWERKEEPER_KILLER_COMPONENTS = listOf(
        "$POWERKEEPER_PKG/com.miui.powerkeeper.powerchecker.PowerCheckerService",
        "$POWERKEEPER_PKG/com.miui.powerkeeper.resource.bigdata.resourcelight.GreenifyService",
    )

    val POWERKEEPER_LOGGING_PROPS = listOf(
        "persist.sys.power.log" to "0",
        "persist.sys.offlinelog.logcat" to "false",
        "persist.sys.offlinelog.logcatkernel" to "false",
        "persist.sys.traceextension.thermal" to "false",
        "persist.sys.unionpower.traceextension" to "false",
    )

    val DAEMON_TELEMETRY_COMPONENTS = listOf(
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.mqsas.jobs.MemoryLeakAnalyzeService",
        "$SYSTEM_DAEMON_PKG/com.miui.daemon.performance.mispeed.CloudServerReceiver",
    )

    val DAEMON_LOGGING_PROPS = listOf(
        "persist.sys.frametimeline.inspector.enable" to "false",
        "persist.sys.enable_miui_coredump" to "false",
    )

    val AD_PACKAGE_SPECS = listOf(
        Triple(
            MSA_GLOBAL_PKG,
            "MSA Global (MIUI System Ads)",
            "Primary Global/EEA HyperOS ad engine for splash, lockscreen, and system app ads.",
        ),
        Triple(
            MSA_CN_PKG,
            "System Ad Solution (CN)",
            "China ROM system ad provider (if present on CN/EU hybrid builds).",
        ),
        Triple(
            ANALYTICS_PKG,
            "Xiaomi Analytics (OneTrack)",
            "Background ad attribution, OneTrack telemetry, and marketing district service.",
        ),
    )

    val MSA_AD_COMPONENTS = listOf(
        "$MSA_GLOBAL_PKG/com.miui.systemAdSolution.splashscreen.SplashScreenService",
        "$MSA_GLOBAL_PKG/com.miui.systemAdSolution.splashscreen.SplashScreenServiceV2",
        "$MSA_GLOBAL_PKG/com.xiaomi.ad.internal.splash.uiprocess.SplashUIService",
        "$MSA_GLOBAL_PKG/com.miui.msa.global.guessyoulike.v1.GlobalGuessYouLikeService",
        "$MSA_GLOBAL_PKG/com.miui.zeus.msa.pub.notificationad.receiver.NotificationAdReceiver",
        "$MSA_GLOBAL_PKG/com.xiaomi.ad.server.AdReceiver",
        "$MSA_GLOBAL_PKG/com.xiaomi.ad.internal.nativestory.PullResourceService",
        "$MSA_GLOBAL_PKG/com.xiaomi.ad.internal.server.WakeupService",
        "$MSA_GLOBAL_PKG/com.miui.systemAdSolution.changeSkin.ChangeSkinService",
        "$MSA_GLOBAL_PKG/com.miui.msa.preinstall.v1.PreinstallService",
        "$MSA_GLOBAL_PKG/com.miui.msa.internal.preinstall.v1.InternalPreInstallService",
        "$MSA_GLOBAL_PKG/com.xiaomi.ad.server.lockscreen.LockScreenAdProvider",
    )

    private val SAFE_DNS_HOST_RE = Regex(
        """^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$""",
    )

    @Volatile
    private var resolvedPowerKeeperTelemetry: List<String>? = null

    @Volatile
    private var resolvedPowerKeeperKiller: List<String>? = null

    @Volatile
    private var resolvedDaemonTelemetry: List<String>? = null

    @Volatile
    private var resolvedMsaComponents: List<String>? = null

    @Volatile
    private var resolvedSecurityCenterTelemetry: List<String>? = null

    fun isSafeManagedAdPackage(pkg: String): Boolean =
        AD_PACKAGE_SPECS.any { it.first == pkg } && ShellRunner.SAFE_PKG_RE.matches(pkg)

    internal fun isValidPrivateDnsHost(host: String): Boolean {
        val clean = host.trim()
        return clean.isNotEmpty() && clean.length <= 253 && SAFE_DNS_HOST_RE.matches(clean)
    }

    internal fun resolveInstalledComponents(
        context: Context,
        packageName: String,
        candidates: List<String>,
    ): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val declaredNames = runCatching {
            val flags = PackageManager.GET_SERVICES or
                PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or
                PackageManager.MATCH_DISABLED_COMPONENTS
            @Suppress("DEPRECATION")
            val pi = context.packageManager.getPackageInfo(packageName, flags)
            buildSet {
                pi.services?.forEach { it.name?.let(::add) }
                pi.receivers?.forEach { it.name?.let(::add) }
                pi.providers?.forEach { it.name?.let(::add) }
            }
        }.getOrNull().orEmpty()
        if (declaredNames.isEmpty()) return candidates
        return candidates.filter { comp ->
            val cls = comp.substringAfter('/', comp)
            cls in declaredNames || comp in declaredNames
        }
    }

    internal fun buildScopedPackageDumpShellCmd(pkg: String): String =
        "dumpsys package ${ShellRunner.shellQuote(pkg)} 2>/dev/null | awk '/^Packages:/{p=1;print;next} p&&/^Hidden system packages:/{exit} p&&/^[A-Za-z]/{exit} p&&/versionName=/{print;next} p&&/^[[:space:]]+User 0:/{u=1;print;next} u&&/^[[:space:]]+User [1-9][0-9]*:/{exit} u&&/^[[:space:]]+(disabledComponents|enabledComponents):/{s=1;print;next} u&&s&&(/^[[:space:]]*\$/||/:/){s=0} u&&s{print}' || true"

    internal fun extractUser0PackageSection(dumpsysLines: List<String>): List<String> {
        val hasPackagesHeader = dumpsysLines.any { it.trim() == "Packages:" }
        val pkgLines = ArrayList<String>(dumpsysLines.size)
        var inPackages = !hasPackagesHeader
        for (raw in dumpsysLines) {
            val trimmed = raw.trim()
            if (trimmed == "Packages:") {
                inPackages = true
                continue
            }
            if (trimmed == "Hidden system packages:") {
                if (inPackages) break
                continue
            }
            if (inPackages && raw.isNotEmpty() && !raw[0].isWhitespace() && trimmed.endsWith(":")) {
                break
            }
            if (inPackages) {
                pkgLines += raw
            }
        }
        val hasUserHeader = pkgLines.any { it.trim().startsWith("User ") }
        if (!hasUserHeader) return pkgLines
        val user0Lines = ArrayList<String>(pkgLines.size)
        var inUser0 = false
        for (raw in pkgLines) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("User ")) {
                if (trimmed.startsWith("User 0:")) {
                    inUser0 = true
                    user0Lines += raw
                } else if (inUser0) {
                    break
                }
                continue
            }
            if (inUser0) {
                user0Lines += raw
            }
        }
        return user0Lines
    }

    internal fun parseComponentSection(
        dumpsysLines: List<String>,
        packageName: String,
        headerName: String,
    ): Set<String> {
        val scoped = extractUser0PackageSection(dumpsysLines)
        val out = linkedSetOf<String>()
        var inSection = false
        for (raw in scoped) {
            val trimmed = raw.trim()
            if (trimmed.equals(headerName, ignoreCase = true)) {
                inSection = true
                continue
            }
            if (inSection) {
                if (trimmed.isEmpty() ||
                    trimmed.endsWith(":") ||
                    trimmed.startsWith("enabledComponents", ignoreCase = true) ||
                    trimmed.startsWith("disabledComponents", ignoreCase = true) ||
                    trimmed.startsWith("runtime permissions", ignoreCase = true) ||
                    trimmed.startsWith("install permissions", ignoreCase = true) ||
                    trimmed.startsWith("User ", ignoreCase = true)
                ) {
                    inSection = false
                    continue
                }
                val token = trimmed.substringBefore(' ').trim()
                if (token.isNotBlank()) {
                    val full = if (token.contains('/')) token else "$packageName/$token"
                    out += full
                    out += token
                }
            }
        }
        return out
    }

    fun parseDisabledComponentNames(dumpsysLines: List<String>, packageName: String): Set<String> =
        parseComponentSection(dumpsysLines, packageName, "disabledComponents:")

    fun countMatchedDisabledComponents(
        disabledSet: Set<String>,
        managedComponents: List<String>,
    ): Int = managedComponents.count { comp ->
        val shortName = comp.substringAfter('/', comp)
        comp in disabledSet || shortName in disabledSet
    }

    fun parsePackageEnabledFromDumpsys(
        dumpsysLines: List<String>,
        fallback: Boolean = true,
    ): Boolean {
        // Look inside Packages -> User 0 line: "User 0: ceDataInode=... installed=true hidden=false ... enabled=3 ..."
        // Android PackageManager enabled states: 0=DEFAULT, 1=ENABLED, 2=DISABLED, 3=DISABLED_USER, 4=DISABLED_UNTIL_USED
        val scoped = extractUser0PackageSection(dumpsysLines)
        for (raw in scoped) {
            val t = raw.trim()
            if (t.startsWith("User 0:") && t.contains("enabled=")) {
                val m = Regex("""enabled=(\d+)""").find(t)
                val code = m?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (code != null) {
                    return code == 0 || code == 1
                }
            }
        }
        return fallback
    }

    fun classifyPowerKeeperMode(
        installed: Boolean,
        telemetryDisabled: Int,
        telemetryTotal: Int,
        killerDisabled: Int,
        killerTotal: Int,
    ): HyperOsPowerKeeperMode {
        if (!installed) return HyperOsPowerKeeperMode.NOT_INSTALLED
        val allTelOff = telemetryTotal > 0 && telemetryDisabled >= telemetryTotal
        val allKillOff = killerTotal > 0 && killerDisabled >= killerTotal
        return when {
            allTelOff && allKillOff -> HyperOsPowerKeeperMode.GAMING_UNLOCKED
            allTelOff && killerDisabled == 0 -> HyperOsPowerKeeperMode.COOL_CLEAN
            telemetryDisabled == 0 && killerDisabled == 0 -> HyperOsPowerKeeperMode.STOCK
            else -> HyperOsPowerKeeperMode.CUSTOM
        }
    }

    fun classifyDaemonMode(
        installed: Boolean,
        telemetryDisabled: Int,
        telemetryTotal: Int,
    ): HyperOsDaemonMode {
        if (!installed) return HyperOsDaemonMode.NOT_INSTALLED
        return when {
            telemetryDisabled == 0 -> HyperOsDaemonMode.STOCK
            telemetryTotal > 0 && telemetryDisabled >= telemetryTotal -> HyperOsDaemonMode.TELEMETRY_SILENCED
            else -> HyperOsDaemonMode.PARTIAL
        }
    }

    private fun StringBuilder.appendTrackedPmCmd(cmd: String) {
        if (cmd.startsWith("pm disable")) {
            appendLine("if $cmd >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); PM_DIS_OK=\$((PM_DIS_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); PM_DIS_FAIL=\$((PM_DIS_FAIL+1)); fi")
        } else {
            appendLine("if $cmd >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
        }
    }

    private fun StringBuilder.appendTrackedCmd(cmd: String) {
        appendLine("if $cmd >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); fi")
    }

    private fun StringBuilder.appendTrackedFooter(
        successMsg: String,
        failMsg: String,
        pmFailMsg: String = failMsg,
        requireAnyOk: Boolean = false,
    ) {
        val qSuccess = ShellRunner.shellQuote(successMsg)
        val qFail = ShellRunner.shellQuote(failMsg)
        val qPmFail = ShellRunner.shellQuote(pmFailMsg)
        appendLine("if [ \"\$PM_DIS_FAIL\" -gt 0 ] && [ \"\$PM_DIS_OK\" -eq 0 ]; then echo $qPmFail; exit 1; fi")
        appendLine("if [ \"\$PM_FAIL\" -gt 0 ] && [ \"\$PM_OK\" -eq 0 ]; then echo $qPmFail; exit 1; fi")
        if (requireAnyOk) {
            appendLine("if [ \"\$OK\" -eq 0 ]; then echo $qFail; exit 1; fi")
        } else {
            appendLine("if [ \"\$OK\" -eq 0 ] && [ \"\$FAIL\" -gt 0 ]; then echo $qFail; exit 1; fi")
        }
        appendLine("SUFFIX=\"\"; if [ \"\$FAIL\" -gt 0 ]; then SUFFIX=\" (partial: \${OK} ok, \${FAIL} skipped)\"; fi")
        appendLine("echo $qSuccess\"\$SUFFIX\"")
    }

    internal fun buildPrivateDnsRestoreCommands(
        priorDnsMode: String,
        priorDnsHost: String,
    ): List<String> {
        val cleanMode = priorDnsMode.trim().lowercase()
        val cleanHost = priorDnsHost.trim()
        return when {
            cleanMode == "hostname" &&
                isValidPrivateDnsHost(cleanHost) &&
                !cleanHost.equals(ADGUARD_DNS_HOST, ignoreCase = true) -> listOf(
                "settings put global private_dns_specifier ${ShellRunner.shellQuote(cleanHost)}",
                "settings put global private_dns_mode hostname",
            )
            cleanMode == "off" -> listOf(
                "settings put global private_dns_mode off",
                "settings delete global private_dns_specifier",
            )
            else -> listOf(
                "settings put global private_dns_mode opportunistic",
                "settings delete global private_dns_specifier",
            )
        }
    }

    fun buildPowerKeeperPresetScript(
        preset: HyperOsPowerKeeperPreset,
        telemetryComponents: List<String> = POWERKEEPER_TELEMETRY_COMPONENTS,
        killerComponents: List<String> = POWERKEEPER_KILLER_COMPONENTS,
    ): String {
        val allManaged = telemetryComponents + killerComponents
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        when (preset) {
            HyperOsPowerKeeperPreset.COOL_CLEAN -> {
                telemetryComponents.forEach { comp ->
                    sb.appendTrackedPmCmd("pm disable ${ShellRunner.shellQuote(comp)}")
                }
                killerComponents.forEach { comp ->
                    sb.appendTrackedPmCmd("pm enable ${ShellRunner.shellQuote(comp)}")
                }
                POWERKEEPER_LOGGING_PROPS.forEach { (k, v) ->
                    sb.appendTrackedCmd("setprop ${ShellRunner.shellQuote(k)} ${ShellRunner.shellQuote(v)}")
                }
                sb.appendTrackedFooter(
                    successMsg = "Applied PowerKeeper Cool & Clean preset.",
                    failMsg = "Failed to apply PowerKeeper Cool & Clean preset (all commands rejected).",
                    pmFailMsg = "Failed to update PowerKeeper components (all pm disable/enable commands rejected).",
                )
            }
            HyperOsPowerKeeperPreset.GAMING_UNLOCKED -> {
                allManaged.forEach { comp ->
                    sb.appendTrackedPmCmd("pm disable ${ShellRunner.shellQuote(comp)}")
                }
                POWERKEEPER_LOGGING_PROPS.forEach { (k, v) ->
                    sb.appendTrackedCmd("setprop ${ShellRunner.shellQuote(k)} ${ShellRunner.shellQuote(v)}")
                }
                sb.appendTrackedFooter(
                    successMsg = "Applied PowerKeeper Gaming / 120Hz Unlock preset.",
                    failMsg = "Failed to apply PowerKeeper Gaming / 120Hz Unlock preset (all commands rejected).",
                    pmFailMsg = "Failed to disable PowerKeeper components (all pm disable commands rejected).",
                )
            }
            HyperOsPowerKeeperPreset.RESTORE_STOCK -> {
                allManaged.forEach { comp ->
                    sb.appendTrackedPmCmd("pm enable ${ShellRunner.shellQuote(comp)}")
                }
                POWERKEEPER_LOGGING_PROPS.forEach { (k, _) ->
                    sb.appendTrackedCmd("setprop ${ShellRunner.shellQuote(k)} ''")
                }
                sb.appendTrackedFooter(
                    successMsg = "Restored PowerKeeper components to stock.",
                    failMsg = "Failed to restore PowerKeeper components (all commands rejected).",
                    pmFailMsg = "Failed to re-enable PowerKeeper components (all pm enable commands rejected).",
                )
            }
        }
        return sb.toString().trim()
    }

    fun buildDaemonScript(
        silenceTelemetry: Boolean,
        telemetryComponents: List<String> = DAEMON_TELEMETRY_COMPONENTS,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        if (silenceTelemetry) {
            DAEMON_STARTUP_JOB_COMPONENTS.forEach { comp ->
                sb.appendLine("pm enable ${ShellRunner.shellQuote(comp)} >/dev/null 2>&1 || true")
            }
            telemetryComponents.forEach { comp ->
                sb.appendTrackedPmCmd("pm disable ${ShellRunner.shellQuote(comp)}")
            }
            DAEMON_LOGGING_PROPS.forEach { (k, v) ->
                sb.appendTrackedCmd("setprop ${ShellRunner.shellQuote(k)} ${ShellRunner.shellQuote(v)}")
            }
            sb.appendTrackedCmd("settings put secure upload_log_pref 0")
            sb.appendTrackedFooter(
                successMsg = "Silenced System Daemon telemetry/dump services (MiuiPerfService kept active).",
                failMsg = "Failed to silence System Daemon telemetry services (all commands rejected).",
                pmFailMsg = "Failed to disable System Daemon telemetry components (all pm disable commands rejected).",
            )
        } else {
            DAEMON_STARTUP_JOB_COMPONENTS.forEach { comp ->
                sb.appendLine("pm enable ${ShellRunner.shellQuote(comp)} >/dev/null 2>&1 || true")
            }
            telemetryComponents.forEach { comp ->
                sb.appendTrackedPmCmd("pm enable ${ShellRunner.shellQuote(comp)}")
            }
            DAEMON_LOGGING_PROPS.forEach { (k, _) ->
                sb.appendTrackedCmd("setprop ${ShellRunner.shellQuote(k)} ''")
            }
            sb.appendTrackedCmd("settings put secure upload_log_pref 1")
            sb.appendTrackedFooter(
                successMsg = "Restored System Daemon components to stock.",
                failMsg = "Failed to restore System Daemon components (all commands rejected).",
                pmFailMsg = "Failed to re-enable System Daemon components (all pm enable commands rejected).",
            )
        }
        return sb.toString().trim()
    }

    fun buildMsaBlockAllScript(
        installedAdPackages: List<String>,
        hasRoot: Boolean,
        msaComponents: List<String> = MSA_AD_COMPONENTS,
    ): String {
        val safePkgs = installedAdPackages.filter { isSafeManagedAdPackage(it) }
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        sb.appendTrackedCmd("settings put secure personalized_ad_enabled 0")
        sb.appendTrackedCmd("settings put global personalized_ad_enabled 0")
        sb.appendLine("content call --uri content://com.miui.systemAdSolution.localad --method deleteLocalAdInfos >/dev/null 2>&1 || true")
        safePkgs.forEach { pkg ->
            val qPkg = ShellRunner.shellQuote(pkg)
            sb.appendTrackedPmCmd("pm disable-user --user 0 $qPkg")
            sb.appendTrackedCmd("pm clear $qPkg")
            sb.appendTrackedCmd("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND ignore")
            sb.appendTrackedCmd("cmd appops set $qPkg WAKE_LOCK ignore")
            sb.appendTrackedCmd("am force-stop $qPkg")
        }
        if (hasRoot && MSA_GLOBAL_PKG in safePkgs) {
            msaComponents.forEach { comp ->
                sb.appendTrackedPmCmd("pm disable ${ShellRunner.shellQuote(comp)}")
            }
        }
        sb.appendTrackedFooter(
            successMsg = "Blocked Xiaomi/HyperOS MSA ads & analytics.",
            failMsg = "Failed to block Xiaomi MSA ads & analytics (all commands rejected).",
            pmFailMsg = "Failed to disable Xiaomi MSA ad packages/components (all pm disable commands rejected).",
        )
        return sb.toString().trim()
    }

    fun buildMsaRestoreAllScript(
        installedAdPackages: List<String>,
        hasRoot: Boolean,
        restorePrivateDns: Boolean = false,
        priorDnsMode: String = "",
        priorDnsHost: String = "",
    ): String = buildMsaRestoreAllScriptInternal(
        installedAdPackages = installedAdPackages,
        hasRoot = hasRoot,
        restorePrivateDns = restorePrivateDns,
        priorDnsMode = priorDnsMode,
        priorDnsHost = priorDnsHost,
        msaComponents = MSA_AD_COMPONENTS,
    )

    private fun buildMsaRestoreAllScriptInternal(
        installedAdPackages: List<String>,
        hasRoot: Boolean,
        restorePrivateDns: Boolean,
        priorDnsMode: String,
        priorDnsHost: String,
        msaComponents: List<String>,
    ): String {
        val safePkgs = installedAdPackages.filter { isSafeManagedAdPackage(it) }
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        if (hasRoot && MSA_GLOBAL_PKG in safePkgs) {
            msaComponents.forEach { comp ->
                sb.appendTrackedPmCmd("pm enable ${ShellRunner.shellQuote(comp)}")
            }
        }
        safePkgs.forEach { pkg ->
            val qPkg = ShellRunner.shellQuote(pkg)
            sb.appendTrackedPmCmd("pm enable --user 0 $qPkg")
            sb.appendTrackedCmd("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND allow")
            sb.appendTrackedCmd("cmd appops set $qPkg WAKE_LOCK allow")
        }
        sb.appendTrackedCmd("settings put secure personalized_ad_enabled 1")
        sb.appendTrackedCmd("settings put global personalized_ad_enabled 1")
        if (restorePrivateDns) {
            buildPrivateDnsRestoreCommands(priorDnsMode, priorDnsHost).forEach { cmd ->
                sb.appendTrackedCmd(cmd)
            }
        }
        sb.appendTrackedFooter(
            successMsg = "Restored Xiaomi MSA ad packages to stock.",
            failMsg = "Failed to restore Xiaomi MSA ad packages (all commands rejected).",
            pmFailMsg = "Failed to re-enable Xiaomi MSA ad packages/components (all pm enable commands rejected).",
        )
        return sb.toString().trim()
    }

    private fun readInstalledPackageVersion(context: Context, pkg: String): Pair<Boolean, String> {
        return runCatching {
            @Suppress("DEPRECATION")
            val pi = context.packageManager.getPackageInfo(pkg, 0)
            true to pi.versionName.orEmpty()
        }.getOrElse { false to "" }
    }

    suspend fun probePowerKeeper(
        context: Context,
        hasRoot: Boolean,
    ): HyperOsPowerKeeperStatus = withContext(Dispatchers.IO) {
        val (installedPm, verName) = readInstalledPackageVersion(context, POWERKEEPER_PKG)
        val telComponents = if (installedPm) {
            resolveInstalledComponents(context, POWERKEEPER_PKG, POWERKEEPER_TELEMETRY_COMPONENTS)
        } else {
            POWERKEEPER_TELEMETRY_COMPONENTS
        }
        val killerComponents = if (installedPm) {
            resolveInstalledComponents(context, POWERKEEPER_PKG, POWERKEEPER_KILLER_COMPONENTS)
        } else {
            POWERKEEPER_KILLER_COMPONENTS
        }
        resolvedPowerKeeperTelemetry = telComponents
        resolvedPowerKeeperKiller = killerComponents

        if (!hasRoot) {
            return@withContext HyperOsPowerKeeperStatus(
                installed = installedPm,
                versionName = verName,
                telemetryTotalCount = telComponents.size,
                killerTotalCount = killerComponents.size,
                mode = if (installedPm) HyperOsPowerKeeperMode.STOCK else HyperOsPowerKeeperMode.NOT_INSTALLED,
                loaded = true,
                rootProbed = false,
            )
        }
        val dumpCmd = buildScopedPackageDumpShellCmd(POWERKEEPER_PKG)
        val script = """
            echo "NAGI_PATH=$(pm path $POWERKEEPER_PKG 2>/dev/null | head -n1)"
            echo "NAGI_LOGPROP=$(getprop persist.sys.power.log 2>/dev/null)"
            echo "NAGI_TRACEPROP=$(getprop persist.sys.traceextension.thermal 2>/dev/null)"
            echo "NAGI_DUMP_BEGIN"
            $dumpCmd
            echo "NAGI_DUMP_END"
        """.trimIndent()
        val (rc, lines) = ShellRunner.runRootCaptureChecked(script, timeoutSeconds = 8L)
        if (rc != 0 || lines.none { it.startsWith("NAGI_PATH=") }) {
            return@withContext HyperOsPowerKeeperStatus(
                installed = installedPm,
                versionName = verName,
                telemetryTotalCount = telComponents.size,
                killerTotalCount = killerComponents.size,
                mode = if (installedPm) HyperOsPowerKeeperMode.STOCK else HyperOsPowerKeeperMode.NOT_INSTALLED,
                lastError = "PowerKeeper probe failed (exit $rc). Check root access and refresh.",
                loaded = true,
                rootProbed = true,
            )
        }
        val hasPath = lines.any { it.startsWith("NAGI_PATH=") && it.substringAfter('=').isNotBlank() }
        val installed = installedPm || hasPath
        if (!installed) {
            return@withContext HyperOsPowerKeeperStatus(
                installed = false,
                telemetryTotalCount = telComponents.size,
                killerTotalCount = killerComponents.size,
                mode = HyperOsPowerKeeperMode.NOT_INSTALLED,
                loaded = true,
                rootProbed = true,
            )
        }
        val logProp = lines.firstOrNull { it.startsWith("NAGI_LOGPROP=") }?.substringAfter('=').orEmpty().trim()
        val traceProp = lines.firstOrNull { it.startsWith("NAGI_TRACEPROP=") }?.substringAfter('=').orEmpty().trim()
        val dumpStart = lines.indexOf("NAGI_DUMP_BEGIN")
        val dumpEnd = lines.indexOf("NAGI_DUMP_END")
        val dumpSlice = if (dumpStart >= 0 && dumpEnd > dumpStart) lines.subList(dumpStart + 1, dumpEnd) else lines
        val disabledSet = parseDisabledComponentNames(dumpSlice, POWERKEEPER_PKG)
        val telDisabled = countMatchedDisabledComponents(disabledSet, telComponents)
        val killDisabled = countMatchedDisabledComponents(disabledSet, killerComponents)
        val mode = classifyPowerKeeperMode(
            installed = true,
            telemetryDisabled = telDisabled,
            telemetryTotal = telComponents.size,
            killerDisabled = killDisabled,
            killerTotal = killerComponents.size,
        )
        HyperOsPowerKeeperStatus(
            installed = true,
            versionName = verName,
            telemetryDisabledCount = telDisabled,
            telemetryTotalCount = telComponents.size,
            killerDisabledCount = killDisabled,
            killerTotalCount = killerComponents.size,
            mode = mode,
            loaded = true,
            rootProbed = true,
        )
    }

    suspend fun applyPowerKeeperPreset(preset: HyperOsPowerKeeperPreset): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildPowerKeeperPresetScript(
                preset = preset,
                telemetryComponents = resolvedPowerKeeperTelemetry ?: POWERKEEPER_TELEMETRY_COMPONENTS,
                killerComponents = resolvedPowerKeeperKiller ?: POWERKEEPER_KILLER_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 12L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Applied ${preset.label}." else "PowerKeeper update failed (rc=$rc)."
        (rc == 0) to msg
    }

    internal fun buildClearPowerKeeperDfpsScript(): String = """
        CLEARED=0
        am force-stop $POWERKEEPER_PKG 2>/dev/null || true
        for dir in "/data/user/0/$POWERKEEPER_PKG/databases" "/data_mirror/data_ce/null/0/$POWERKEEPER_PKG/databases" "/data/data/$POWERKEEPER_PKG/databases"; do
            if [ -f "${'$'}dir/highrefreshrate.db" ] || [ -f "${'$'}dir/highrefreshrate.db-journal" ] || [ -f "${'$'}dir/highrefreshrate.db-wal" ]; then
                rm -f "${'$'}dir/highrefreshrate.db" "${'$'}dir/highrefreshrate.db-journal" "${'$'}dir/highrefreshrate.db-wal" "${'$'}dir/highrefreshrate.db-shm" 2>/dev/null || exit 1
                CLEARED=1
                break
            fi
        done
        if [ "${'$'}CLEARED" -eq 1 ]; then
            echo "Cleared PowerKeeper DFPS / high-refresh cache (user battery rules preserved)."
        else
            echo "PowerKeeper DFPS cache was already empty (PowerKeeper stopped)."
        fi
    """.trimIndent()

    suspend fun clearPowerKeeperDfpsCache(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(buildClearPowerKeeperDfpsScript(), { out += it }, timeoutSeconds = 10L)
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Cleared PowerKeeper DFPS cache." else "Failed to clear PowerKeeper cache (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun probeSystemDaemon(
        context: Context,
        hasRoot: Boolean,
    ): HyperOsDaemonStatus = withContext(Dispatchers.IO) {
        val (installedPm, verName) = readInstalledPackageVersion(context, SYSTEM_DAEMON_PKG)
        val daemonComponents = if (installedPm) {
            resolveInstalledComponents(context, SYSTEM_DAEMON_PKG, DAEMON_TELEMETRY_COMPONENTS)
        } else {
            DAEMON_TELEMETRY_COMPONENTS
        }
        resolvedDaemonTelemetry = daemonComponents

        if (!hasRoot) {
            return@withContext HyperOsDaemonStatus(
                installed = installedPm,
                versionName = verName,
                telemetryTotalCount = daemonComponents.size,
                mode = if (installedPm) HyperOsDaemonMode.STOCK else HyperOsDaemonMode.NOT_INSTALLED,
                loaded = true,
                rootProbed = false,
            )
        }
        val dumpCmd = buildScopedPackageDumpShellCmd(SYSTEM_DAEMON_PKG)
        val script = """
            echo "NAGI_PATH=$(pm path $SYSTEM_DAEMON_PKG 2>/dev/null | head -n1)"
            echo "NAGI_UPLOAD=$(settings get secure upload_log_pref 2>/dev/null)"
            for d in /data/mqsas /data/miuilog/stability /data/miuilog/hyperlogmanager; do
                if [ -d "${'$'}d" ]; then
                    set -- $(du -sk "${'$'}d" 2>/dev/null || true)
                    case "${'$'}{1:-}" in ''|*[!0-9]*) ;; *) echo "NAGI_MQS_DIR_KB=${'$'}1" ;; esac
                fi
            done
            echo "NAGI_DUMP_BEGIN"
            $dumpCmd
            echo "NAGI_DUMP_END"
        """.trimIndent()
        val (rc, lines) = ShellRunner.runRootCaptureChecked(script, timeoutSeconds = 8L)
        if (rc != 0 || lines.none { it.startsWith("NAGI_PATH=") }) {
            return@withContext HyperOsDaemonStatus(
                installed = installedPm,
                versionName = verName,
                telemetryTotalCount = daemonComponents.size,
                mode = if (installedPm) HyperOsDaemonMode.STOCK else HyperOsDaemonMode.NOT_INSTALLED,
                lastError = "System Daemon probe failed (exit $rc). Check root access and refresh.",
                loaded = true,
                rootProbed = true,
            )
        }
        val hasPath = lines.any { it.startsWith("NAGI_PATH=") && it.substringAfter('=').isNotBlank() }
        val installed = installedPm || hasPath
        if (!installed) {
            return@withContext HyperOsDaemonStatus(
                installed = false,
                telemetryTotalCount = daemonComponents.size,
                mode = HyperOsDaemonMode.NOT_INSTALLED,
                loaded = true,
                rootProbed = true,
            )
        }
        val uploadVal = lines.firstOrNull { it.startsWith("NAGI_UPLOAD=") }?.substringAfter('=').orEmpty().trim()
        var mqsBytes = 0L
        for (line in lines) {
            if (!line.startsWith("NAGI_MQS_DIR_KB=")) continue
            val kb = line.substringAfter('=').trim().toLongOrNull() ?: continue
            val addBytes = if (kb > Long.MAX_VALUE / 1024L) Long.MAX_VALUE else kb.coerceAtLeast(0L) * 1024L
            mqsBytes = if (mqsBytes > Long.MAX_VALUE - addBytes) Long.MAX_VALUE else mqsBytes + addBytes
        }
        val dumpStart = lines.indexOf("NAGI_DUMP_BEGIN")
        val dumpEnd = lines.indexOf("NAGI_DUMP_END")
        val dumpSlice = if (dumpStart >= 0 && dumpEnd > dumpStart) lines.subList(dumpStart + 1, dumpEnd) else lines
        val disabledSet = parseDisabledComponentNames(dumpSlice, SYSTEM_DAEMON_PKG)
        val telDisabled = countMatchedDisabledComponents(disabledSet, daemonComponents)
        HyperOsDaemonStatus(
            installed = true,
            versionName = verName,
            telemetryDisabledCount = telDisabled,
            telemetryTotalCount = daemonComponents.size,
            mqsDumpSizeBytes = mqsBytes,
            mode = classifyDaemonMode(true, telDisabled, daemonComponents.size),
            loaded = true,
            rootProbed = true,
        )
    }

    suspend fun setSystemDaemonTelemetrySilenced(silence: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildDaemonScript(
                silenceTelemetry = silence,
                telemetryComponents = resolvedDaemonTelemetry ?: DAEMON_TELEMETRY_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 12L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated System Daemon." else "System Daemon update failed (rc=$rc)."
        (rc == 0) to msg
    }

    internal fun buildClearMqsDumpLogsScript(): String = """
        if [ ! -d /data/mqsas ] && [ ! -d /data/miuilog ]; then
            echo "No /data/mqsas or /data/miuilog directory on this ROM."
            exit 0
        fi
        OK=0; FAIL=0
        if [ -d /data/mqsas ]; then
            for sub in online offline anr bugReport hang frametimeline camera bluetooth aftersale aging temp actresumetimeout appbootfail appmultianr fwscouthang fwscoutnormally fwscoutslow common; do
                if [ -d "/data/mqsas/${'$'}sub" ]; then
                    if find "/data/mqsas/${'$'}sub" -type f -delete 2>/dev/null; then
                        OK=${'$'}((OK + 1))
                    else
                        FAIL=${'$'}((FAIL + 1))
                    fi
                fi
            done
        fi
        if [ -d /data/miuilog/stability ]; then
            for sub in fdtrack hprof memleak nativecrash resleak scout; do
                if [ -d "/data/miuilog/stability/${'$'}sub" ]; then
                    if find "/data/miuilog/stability/${'$'}sub" -type f -delete 2>/dev/null; then
                        OK=${'$'}((OK + 1))
                    else
                        FAIL=${'$'}((FAIL + 1))
                    fi
                fi
            done
        fi
        if [ -d /data/miuilog/hyperlogmanager ]; then
            if find /data/miuilog/hyperlogmanager -type f -delete 2>/dev/null; then
                OK=${'$'}((OK + 1))
            else
                FAIL=${'$'}((FAIL + 1))
            fi
        fi
        if [ "${'$'}OK" -eq 0 ] && [ "${'$'}FAIL" -gt 0 ]; then
            echo "! Failed to clear HyperOS MQS / stability dump logs (fail=${'$'}FAIL)."
            exit 1
        fi
        echo "Cleared HyperOS MQS & stability dump logs safely (ok=${'$'}OK, fail=${'$'}FAIL)."
    """.trimIndent()

    suspend fun clearMqsDumpLogs(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(buildClearMqsDumpLogsScript(), { out += it }, timeoutSeconds = 10L)
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Cleared MQS logs." else "Failed to clear MQS logs (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun probeXiaomiMsaStatus(
        context: Context,
        hasShellPrivilege: Boolean,
        hasRoot: Boolean,
    ): XiaomiMsaAdBlockStatus = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val initialPkgs = AD_PACKAGE_SPECS.map { (pkg, label, desc) ->
            val info = runCatching {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }.getOrNull()
            XiaomiAdPackageState(
                packageName = pkg,
                label = label,
                description = desc,
                installed = info != null,
                enabled = info?.enabled == true,
            )
        }
        val msaInstalledPm = initialPkgs.any { it.packageName == MSA_GLOBAL_PKG && it.installed }
        val msaComponents = if (msaInstalledPm) {
            resolveInstalledComponents(context, MSA_GLOBAL_PKG, MSA_AD_COMPONENTS)
        } else {
            MSA_AD_COMPONENTS
        }
        resolvedMsaComponents = msaComponents

        if (!hasShellPrivilege) {
            return@withContext XiaomiMsaAdBlockStatus(
                packages = initialPkgs,
                msaComponentsTotal = msaComponents.size,
                loaded = true,
                shellProbed = false,
                rootProbed = false,
            )
        }

        val sb = StringBuilder()
        sb.appendLine("echo \"NAGI_PERS_SEC=$(settings get secure personalized_ad_enabled 2>/dev/null)\"")
        sb.appendLine("echo \"NAGI_PERS_GLB=$(settings get global personalized_ad_enabled 2>/dev/null)\"")
        sb.appendLine("echo \"NAGI_UPLOAD=$(settings get secure upload_log_pref 2>/dev/null)\"")
        sb.appendLine("echo \"NAGI_DNS_MODE=$(settings get global private_dns_mode 2>/dev/null)\"")
        sb.appendLine("echo \"NAGI_DNS_HOST=$(settings get global private_dns_specifier 2>/dev/null)\"")
        AD_PACKAGE_SPECS.forEach { (pkg, _, _) ->
            sb.appendLine("echo \"NAGI_PKG_START=$pkg\"")
            sb.appendLine("echo \"NAGI_PKG_PATH=$(pm path ${ShellRunner.shellQuote(pkg)} 2>/dev/null | head -n1)\"")
            sb.appendLine(buildScopedPackageDumpShellCmd(pkg))
            sb.appendLine("echo \"NAGI_PKG_END=$pkg\"")
        }
        val (rc, lines) = ShellRunner.runShellCaptureChecked(sb.toString(), timeoutSeconds = 10L)
        if (rc != 0 || lines.none { it.startsWith("NAGI_DNS_MODE=") }) {
            return@withContext XiaomiMsaAdBlockStatus(
                packages = initialPkgs,
                msaComponentsTotal = msaComponents.size,
                loaded = true,
                shellProbed = true,
                rootProbed = hasRoot,
                lastError = "Ad package probe failed (exit $rc). Check Root/Shizuku and refresh.",
            )
        }
        val persSec = lines.firstOrNull { it.startsWith("NAGI_PERS_SEC=") }?.substringAfter('=').orEmpty().trim()
        val persGlb = lines.firstOrNull { it.startsWith("NAGI_PERS_GLB=") }?.substringAfter('=').orEmpty().trim()
        val uploadVal = lines.firstOrNull { it.startsWith("NAGI_UPLOAD=") }?.substringAfter('=').orEmpty().trim()
        val dnsMode = lines.firstOrNull { it.startsWith("NAGI_DNS_MODE=") }?.substringAfter('=').orEmpty().trim().takeIf { it != "null" }.orEmpty()
        val dnsHost = lines.firstOrNull { it.startsWith("NAGI_DNS_HOST=") }?.substringAfter('=').orEmpty().trim().takeIf { it != "null" }.orEmpty()

        val updatedPkgs = mutableListOf<XiaomiAdPackageState>()
        var msaCompDisabled = 0
        for (base in initialPkgs) {
            val startIdx = lines.indexOf("NAGI_PKG_START=${base.packageName}")
            val endIdx = lines.indexOf("NAGI_PKG_END=${base.packageName}")
            if (startIdx >= 0 && endIdx > startIdx) {
                val slice = lines.subList(startIdx + 1, endIdx)
                val hasPath = slice.any { it.startsWith("NAGI_PKG_PATH=") && it.substringAfter('=').isNotBlank() }
                val installed = base.installed || hasPath
                val enabled = if (installed) parsePackageEnabledFromDumpsys(slice, fallback = base.enabled) else false
                if (base.packageName == MSA_GLOBAL_PKG && installed && hasRoot) {
                    val dis = parseDisabledComponentNames(slice, MSA_GLOBAL_PKG)
                    msaCompDisabled = countMatchedDisabledComponents(dis, msaComponents)
                }
                updatedPkgs += base.copy(installed = installed, enabled = enabled)
            } else {
                updatedPkgs += base
            }
        }

        XiaomiMsaAdBlockStatus(
            packages = updatedPkgs,
            msaComponentsTotal = msaComponents.size,
            privateDnsMode = dnsMode,
            privateDnsHost = dnsHost,
            loaded = true,
            shellProbed = true,
            rootProbed = hasRoot,
        )
    }

    suspend fun setSingleXiaomiAdPackageEnabled(
        packageName: String,
        enable: Boolean,
        hasRoot: Boolean,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!isSafeManagedAdPackage(packageName)) {
            return@withContext false to "Refused: $packageName is not a managed Xiaomi ad package."
        }
        val msaComponents = resolvedMsaComponents ?: MSA_AD_COMPONENTS
        val qPkg = ShellRunner.shellQuote(packageName)
        val sb = StringBuilder()
        if (enable) {
            if (hasRoot && packageName == MSA_GLOBAL_PKG) {
                msaComponents.forEach { comp ->
                    sb.appendLine("pm enable ${ShellRunner.shellQuote(comp)} >/dev/null 2>&1 || true")
                }
            }
            sb.appendLine("pm enable --user 0 $qPkg 2>&1 || exit 1")
            sb.appendLine("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true")
            sb.appendLine("cmd appops set $qPkg WAKE_LOCK allow >/dev/null 2>&1 || true")
            sb.appendLine("echo 'Enabled $packageName.'")
        } else {
            sb.appendLine("pm disable-user --user 0 $qPkg 2>&1 || exit 1")
            sb.appendLine("pm clear $qPkg >/dev/null 2>&1 || true")
            sb.appendLine("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND ignore >/dev/null 2>&1 || true")
            sb.appendLine("cmd appops set $qPkg WAKE_LOCK ignore >/dev/null 2>&1 || true")
            sb.appendLine("am force-stop $qPkg >/dev/null 2>&1 || true")
            if (hasRoot && packageName == MSA_GLOBAL_PKG) {
                msaComponents.forEach { comp ->
                    sb.appendLine("pm disable ${ShellRunner.shellQuote(comp)} >/dev/null 2>&1 || true")
                }
            }
            sb.appendLine("echo 'Disabled $packageName.'")
        }
        val out = mutableListOf<String>()
        val rc = ShellRunner.runShellStreaming(sb.toString(), { out += it }, timeoutSeconds = 12L)
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated $packageName." else "Failed to update $packageName (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun blockAllXiaomiAds(
        installedAdPackages: List<String>,
        hasRoot: Boolean,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runShellStreaming(
            script = buildMsaBlockAllScript(
                installedAdPackages = installedAdPackages,
                hasRoot = hasRoot,
                msaComponents = resolvedMsaComponents ?: MSA_AD_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 15L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Blocked Xiaomi MSA ads." else "MSA ad block failed (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun restoreAllXiaomiAds(
        installedAdPackages: List<String>,
        hasRoot: Boolean,
        restorePrivateDns: Boolean = false,
        priorDnsMode: String = "",
        priorDnsHost: String = "",
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runShellStreaming(
            script = buildMsaRestoreAllScriptInternal(
                installedAdPackages = installedAdPackages,
                hasRoot = hasRoot,
                restorePrivateDns = restorePrivateDns,
                priorDnsMode = priorDnsMode,
                priorDnsHost = priorDnsHost,
                msaComponents = resolvedMsaComponents ?: MSA_AD_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 15L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Restored Xiaomi MSA packages." else "MSA restore failed (rc=$rc)."
        rc to msg
    }

    suspend fun setAdGuardPrivateDns(
        enable: Boolean,
        priorDnsMode: String = "",
        priorDnsHost: String = "",
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val script = if (enable) {
            """
            settings put global private_dns_specifier ${ShellRunner.shellQuote(ADGUARD_DNS_HOST)} 2>&1 || exit 1
            settings put global private_dns_mode hostname 2>&1 || exit 1
            echo "Private DNS set to $ADGUARD_DNS_HOST."
            """.trimIndent()
        } else {
            val restoreCmds = buildPrivateDnsRestoreCommands(priorDnsMode, priorDnsHost)
            val cleanMode = priorDnsMode.trim().lowercase()
            val cleanHost = priorDnsHost.trim()
            val restoreLabel = when {
                cleanMode == "hostname" &&
                    isValidPrivateDnsHost(cleanHost) &&
                    !cleanHost.equals(ADGUARD_DNS_HOST, ignoreCase = true) ->
                    "Private DNS restored to $cleanHost."
                cleanMode == "off" ->
                    "Private DNS restored to Off."
                else ->
                    "Private DNS restored to Automatic (opportunistic)."
            }
            val qLabel = ShellRunner.shellQuote(restoreLabel)
            buildString {
                restoreCmds.forEach { cmd ->
                    if (cmd.startsWith("settings delete ")) {
                        appendLine("$cmd 2>/dev/null || true")
                    } else {
                        appendLine("$cmd 2>&1 || exit 1")
                    }
                }
                appendLine("echo $qLabel")
            }.trim()
        }
        val out = mutableListOf<String>()
        val rc = ShellRunner.runShellStreaming(script, { out += it }, timeoutSeconds = 8L)
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated Private DNS." else "Failed to update Private DNS (rc=$rc)."
        rc to msg
    }

    fun isKernelCoolDownBootEnabled(context: Context): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getBoolean(KEY_COOLDOWN_KERNEL_BOOT, false)
    }

    fun setKernelCoolDownBootEnabled(context: Context, enabled: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_COOLDOWN_KERNEL_BOOT, enabled).apply()
    }

    internal fun resolveTelemetryBootEnabled(
        hasExplicitKey: Boolean,
        explicitValue: Boolean,
    ): Boolean = hasExplicitKey && explicitValue

    fun isTelemetryCoolDownBootEnabled(context: Context): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return resolveTelemetryBootEnabled(
            hasExplicitKey = sp.contains(KEY_COOLDOWN_TELEMETRY_BOOT),
            explicitValue = sp.getBoolean(KEY_COOLDOWN_TELEMETRY_BOOT, false),
        )
    }

    internal fun buildHyperOsAutoStartAllowScript(pkg: String): String {
        val clean = pkg.trim()
        if (!ShellRunner.SAFE_PKG_RE.matches(clean)) return ""
        val qPkg = ShellRunner.shellQuote(clean)
        return buildString {
            appendLine("if [ -z \"\$(getprop ro.miui.ui.version.name 2>/dev/null)\" ]; then echo 'NAGI_AS_SKIP=1'; exit 0; fi")
            // Skip AOSP/AOSPA ROMs with spoofed ro.miui.ui.version.name when real MIUI userspace is absent.
            appendLine("if [ ! -f /system/framework/miui-framework.jar ] && [ ! -d /system_ext/app/MiuiDaemon ] && ! pm path com.miui.securitycenter >/dev/null 2>&1; then echo 'NAGI_AS_SKIP=1'; exit 0; fi")
            appendLine("cmd appops set --user 0 $qPkg 10008 allow 2>/dev/null || true")
            appendLine("cmd appops set --user 0 $qPkg 10021 allow 2>/dev/null || true")
            appendLine("cmd appops set --uid $qPkg 10021 allow 2>/dev/null || true")
            appendLine("cmd appops set --user 0 $qPkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true")
            appendLine("cmd appops write-settings >/dev/null 2>&1 || true")
            appendLine("dumpsys deviceidle whitelist +$qPkg >/dev/null 2>&1 || true")
            appendLine("echo \"NAGI_AS_OP10008=\$(cmd appops get --user 0 $qPkg 10008 2>/dev/null | head -n1)\"")
            appendLine("echo \"NAGI_AS_OP10021=\$(cmd appops get --user 0 $qPkg 10021 2>/dev/null | head -n1)\"")
        }.trimEnd()
    }

    internal fun parseHyperOsAutoStartResult(lines: List<String>): Pair<Boolean, String> {
        if (lines.any { it.trim() == "NAGI_AS_SKIP=1" }) {
            return true to "HyperOS not detected; skipped MIUI autostart rules."
        }
        val kv = ShellRunner.parseRootTelemetryBatch(lines)
        val op10008 = kv["NAGI_AS_OP10008"].orEmpty().trim()
        val op10021 = kv["NAGI_AS_OP10021"].orEmpty().trim()
        if (op10008.equals("No operations.", ignoreCase = true) && op10021.equals("No operations.", ignoreCase = true)) {
            return true to "MIUI autostart ops not present on this ROM; skipped."
        }
        val ok10008 = op10008.contains("allow", ignoreCase = true)
        val ok10021 = op10021.contains("allow", ignoreCase = true)
        return when {
            ok10008 && ok10021 -> true to "Allowed HyperOS Autostart and background start for Nagi."
            ok10008 && !ok10021 -> false to "Autostart allowed, but background start (10021) is still blocked (${op10021.ifBlank { "unknown" }})."
            !ok10008 && ok10021 -> false to "Background start allowed, but Autostart (10008) is still blocked (${op10008.ifBlank { "unknown" }})."
            else -> false to "HyperOS blocked Autostart/background start (10008=${op10008.ifBlank { "?" }}, 10021=${op10021.ifBlank { "?" }})."
        }
    }

    suspend fun ensureHyperOsAutoStartAllowed(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val script = buildHyperOsAutoStartAllowScript(context.packageName)
        if (script.isBlank()) return@withContext false to "Invalid package name."
        val (rc, lines) = ShellRunner.runRootCaptureChecked(script, timeoutSeconds = 8L)
        if (rc != 0) return@withContext false to "Autostart check failed (exit $rc)."
        parseHyperOsAutoStartResult(lines)
    }

    fun setTelemetryCoolDownBootEnabled(context: Context, enabled: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_COOLDOWN_TELEMETRY_BOOT, enabled).apply()
    }

    fun buildHyperOsLogcatSilenceScript(silence: Boolean): String {
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        val targetVal = if (silence) "S" else ""
        val qVal = ShellRunner.shellQuote(targetVal)
        HYPEROS_NOISY_LOG_TAGS.forEach { tag ->
            val qPersist = ShellRunner.shellQuote("persist.log.tag.$tag")
            val qLive = ShellRunner.shellQuote("log.tag.$tag")
            sb.appendTrackedCmd("setprop $qPersist $qVal")
            sb.appendTrackedCmd("setprop $qLive $qVal")
        }
        sb.appendTrackedFooter(
            successMsg = if (silence) {
                "Silenced ${HYPEROS_NOISY_LOG_TAGS.size} HyperOS debug logcat tags."
            } else {
                "Restored HyperOS debug logcat tags to stock."
            },
            failMsg = "Failed to update HyperOS logcat tag properties.",
        )
        return sb.toString().trim()
    }

    fun buildHyperOsBloatToggleScript(
        packages: List<String>,
        freeze: Boolean,
        stopNativeServices: Boolean,
    ): String {
        val safePkgs = packages.distinct().filter { it in COOLDOWN_ALLOWED_BLOAT_PKGS && ShellRunner.SAFE_PKG_RE.matches(it) }
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0; LAST_ERR=''")
        if (stopNativeServices) {
            if (freeze) {
                sb.appendTrackedCmd("setprop persist.sys.misight.enable false")
                HYPEROS_NATIVE_TELEMETRY_SERVICES.forEach { svc ->
                    val qSvc = ShellRunner.shellQuote(svc)
                    sb.appendLine("if [ -n \"\$(getprop init.svc.$svc 2>/dev/null)\" ]; then if stop $qSvc >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); LAST_ERR='stop $svc failed'; fi; fi")
                }
            } else {
                sb.appendTrackedCmd("setprop persist.sys.misight.enable ''")
                HYPEROS_NATIVE_TELEMETRY_SERVICES.forEach { svc ->
                    val qSvc = ShellRunner.shellQuote(svc)
                    sb.appendLine("if [ -n \"\$(getprop init.svc.$svc 2>/dev/null)\" ]; then if start $qSvc >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); LAST_ERR='start $svc failed'; fi; fi")
                }
            }
        }
        safePkgs.forEach { pkg ->
            val qPkg = ShellRunner.shellQuote(pkg)
            if (freeze) {
                sb.appendLine("if _err=\$(pm disable $qPkg 2>&1) || _err=\$(pm disable-user --user 0 $qPkg 2>&1); then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); PM_DIS_OK=\$((PM_DIS_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); PM_DIS_FAIL=\$((PM_DIS_FAIL+1)); LAST_ERR=\$(printf '%s' \"\$_err\" | head -n1 | tr '\\r\\n' '  '); fi")
                sb.appendTrackedCmd("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND ignore")
                sb.appendLine("am force-stop $qPkg >/dev/null 2>&1 || true")
            } else {
                sb.appendLine("pm enable $qPkg >/dev/null 2>&1 || true")
                sb.appendLine("if _err=\$(pm enable --user 0 $qPkg 2>&1); then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); LAST_ERR=\$(printf '%s' \"\$_err\" | head -n1 | tr '\\r\\n' '  '); fi")
                sb.appendTrackedCmd("cmd appops set $qPkg RUN_ANY_IN_BACKGROUND allow")
            }
        }
        if (safePkgs.isEmpty() && !stopNativeServices) {
            sb.appendLine("echo 'No matching HyperOS packages installed.'")
            return sb.toString().trim()
        }
        if (freeze) {
            sb.appendLine("if [ \"\$PM_DIS_FAIL\" -gt 0 ]; then echo \"Frozen \$PM_DIS_OK/${safePkgs.size} package(s): \$LAST_ERR\"; exit 1; fi")
            if (stopNativeServices) {
                sb.appendLine("if [ \"\$FAIL\" -gt 0 ] && [ -n \"\$LAST_ERR\" ]; then echo \"Native service error: \$LAST_ERR\"; exit 1; fi")
            }
            sb.appendLine("if [ \"\$OK\" -eq 0 ] && [ \"\$FAIL\" -gt 0 ]; then echo \"Failed to freeze HyperOS telemetry: \$LAST_ERR\"; exit 1; fi")
            sb.appendLine("echo \"Frozen \$PM_DIS_OK/${safePkgs.size} HyperOS background package(s).\"")
        } else {
            sb.appendLine("if [ \"\$PM_FAIL\" -gt 0 ]; then echo \"Restored \$PM_OK/${safePkgs.size} package(s): \$LAST_ERR\"; exit 1; fi")
            if (stopNativeServices) {
                sb.appendLine("if [ \"\$FAIL\" -gt 0 ] && [ -n \"\$LAST_ERR\" ]; then echo \"Native service error: \$LAST_ERR\"; exit 1; fi")
            }
            sb.appendLine("if [ \"\$OK\" -eq 0 ] && [ \"\$FAIL\" -gt 0 ]; then echo \"Failed to restore HyperOS telemetry: \$LAST_ERR\"; exit 1; fi")
            sb.appendLine("echo \"Restored \$PM_OK/${safePkgs.size} HyperOS background package(s).\"")
        }
        return sb.toString().trim()
    }

    fun buildHyperOsKernelCoolDownScript(enable: Boolean): String {
        val qBackup = ShellRunner.shellQuote(COOLDOWN_STOCK_BACKUP_FILE)
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        sb.appendLine("BACKUP=$qBackup")
        if (enable) {
            sb.appendLine("umask 077")
            sb.appendLine("mkdir -p /data/adb/nagi 2>/dev/null || true")
            sb.appendLine("if [ ! -s \"\$BACKUP\" ] && [ ! -L \"\$BACKUP\" ]; then")
            sb.appendLine("  _btmp=\"\$BACKUP.tmp\"")
            sb.appendLine("  rm -f \"\$_btmp\" 2>/dev/null || true")
            sb.appendLine("  : > \"\$_btmp\"")
            sb.appendLine("  if [ -r /proc/sys/vm/page-cluster ]; then")
            sb.appendLine("    printf '/proc/sys/vm/page-cluster=%s\\n' \"\$(cat /proc/sys/vm/page-cluster 2>/dev/null)\" >> \"\$_btmp\"")
            sb.appendLine("  fi")
            sb.appendLine("  for _w in /sys/devices/system/cpu/cpufreq/policy*/walt/up_rate_limit_us /sys/devices/system/cpu/cpufreq/policy*/walt/pl /sys/devices/system/cpu/cpufreq/policy*/walt/rtg_boost_freq; do")
            sb.appendLine("    [ -r \"\$_w\" ] || continue")
            sb.appendLine("    printf '%s=%s\\n' \"\$_w\" \"\$(cat \"\$_w\" 2>/dev/null)\" >> \"\$_btmp\"")
            sb.appendLine("  done")
            sb.appendLine("  if [ -s \"\$_btmp\" ] && [ ! -L \"\$_btmp\" ]; then chmod 0600 \"\$_btmp\" 2>/dev/null || true; mv -f \"\$_btmp\" \"\$BACKUP\" 2>/dev/null || rm -f \"\$_btmp\"; chmod 0600 \"\$BACKUP\" 2>/dev/null || true; else rm -f \"\$_btmp\"; fi")
            sb.appendLine("fi")
            sb.appendLine("if [ -w /proc/sys/vm/page-cluster ]; then printf '0\\n' > /proc/sys/vm/page-cluster 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("for _p in /sys/devices/system/cpu/cpufreq/policy*/walt; do")
            sb.appendLine("  [ -d \"\$_p\" ] || continue")
            sb.appendLine("  if [ -w \"\$_p/up_rate_limit_us\" ]; then printf '1000\\n' > \"\$_p/up_rate_limit_us\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("  if [ -w \"\$_p/pl\" ]; then printf '0\\n' > \"\$_p/pl\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("  if [ -w \"\$_p/rtg_boost_freq\" ]; then printf '0\\n' > \"\$_p/rtg_boost_freq\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("done")
            sb.appendTrackedFooter(
                successMsg = "Applied ZRAM page-cluster=0 and WALT daily cool-down.",
                failMsg = "No writable ZRAM/WALT cool-down nodes found.",
                requireAnyOk = true,
            )
        } else {
            sb.appendLine("SKIP=0")
            sb.appendLine("if [ -s \"\$BACKUP\" ] && [ ! -L \"\$BACKUP\" ]; then")
            sb.appendLine("  while IFS='=' read -r _k _v; do")
            sb.appendLine("    case \"\$_k\" in")
            sb.appendLine("      /proc/sys/vm/page-cluster|/sys/devices/system/cpu/cpufreq/policy*/walt/up_rate_limit_us|/sys/devices/system/cpu/cpufreq/policy*/walt/pl|/sys/devices/system/cpu/cpufreq/policy*/walt/rtg_boost_freq)")
            sb.appendLine("        case \"\$_k\" in *..*) continue ;; esac")
            sb.appendLine("        if [ -w \"\$_k\" ] && [ -n \"\$_v\" ]; then")
            sb.appendLine("          printf '%s\\n' \"\$_v\" > \"\$_k\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1))")
            sb.appendLine("        else")
            sb.appendLine("          SKIP=\$((SKIP+1))")
            sb.appendLine("        fi")
            sb.appendLine("        ;;")
            sb.appendLine("    esac")
            sb.appendLine("  done < \"\$BACKUP\"")
            sb.appendLine("  if [ \"\$OK\" -gt 0 ] && [ \"\$FAIL\" -eq 0 ] && [ \"\$SKIP\" -eq 0 ]; then rm -f \"\$BACKUP\" 2>/dev/null || true; fi")
            sb.appendLine("else")
            sb.appendLine("  if [ -w /proc/sys/vm/page-cluster ]; then printf '3\\n' > /proc/sys/vm/page-cluster 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("  for _p in /sys/devices/system/cpu/cpufreq/policy*/walt; do")
            sb.appendLine("    [ -d \"\$_p\" ] || continue")
            sb.appendLine("    if [ -w \"\$_p/up_rate_limit_us\" ]; then printf '0\\n' > \"\$_p/up_rate_limit_us\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("    if [ -w \"\$_p/pl\" ]; then printf '1\\n' > \"\$_p/pl\" 2>/dev/null && OK=\$((OK+1)) || FAIL=\$((FAIL+1)); fi")
            sb.appendLine("  done")
            sb.appendLine("fi")
            sb.appendTrackedFooter(
                successMsg = "Restored ZRAM page-cluster and WALT values to stock.",
                failMsg = "Failed to restore ZRAM/WALT stock values (backup kept if present).",
                requireAnyOk = true,
            )
        }
        return sb.toString().trim()
    }

    internal fun buildProbeHyperOsCoolDownScript(): String {
        val allManaged = HYPEROS_TELEMETRY_BLOAT_PKGS + HYPEROS_INTERCONNECT_AI_PKGS
        val pkgRegex = allManaged.joinToString("|") { "^package:" + it.replace(".", "\\.") + "$" }
        val qBackup = ShellRunner.shellQuote(COOLDOWN_STOCK_BACKUP_FILE)
        return buildString {
            appendLine("SILENCED=0")
            HYPEROS_NOISY_LOG_TAGS.forEach { tag ->
                val qPersist = ShellRunner.shellQuote("persist.log.tag.$tag")
                appendLine("[ \"\$(getprop $qPersist 2>/dev/null)\" = 'S' ] && SILENCED=\$((SILENCED+1))")
            }
            appendLine("echo \"NAGI_LOG_SIL=\$SILENCED\"")
            appendLine("echo \"NAGI_MISIGHT=\$(getprop init.svc.misight 2>/dev/null)\"")
            appendLine("echo \"NAGI_VMISIGHT=\$(getprop init.svc.vendor.mi_misight 2>/dev/null)\"")
            appendLine("echo \"NAGI_MISIGHT_PROP=\$(getprop persist.sys.misight.enable 2>/dev/null)\"")
            appendLine("echo \"NAGI_PC=\$(cat /proc/sys/vm/page-cluster 2>/dev/null || echo -1)\"")
            appendLine("if [ -s $qBackup ]; then echo 'NAGI_BAK=1'; else echo 'NAGI_BAK=0'; fi")
            appendLine("WALT_TOTAL=0; WALT_COOL_CNT=0")
            appendLine("for _p in /sys/devices/system/cpu/cpufreq/policy*/walt; do")
            appendLine("  [ -d \"\$_p\" ] || continue")
            appendLine("  WALT_TOTAL=\$((WALT_TOTAL+1))")
            appendLine("  _up=\$(cat \"\$_p/up_rate_limit_us\" 2>/dev/null || echo -1)")
            appendLine("  _pl=\$(cat \"\$_p/pl\" 2>/dev/null || echo -1)")
            appendLine("  if [ \"\$_up\" -ge 500 ] 2>/dev/null && [ \"\$_pl\" = '0' ]; then WALT_COOL_CNT=\$((WALT_COOL_CNT+1)); fi")
            appendLine("done")
            appendLine("if [ \"\$WALT_TOTAL\" -gt 0 ]; then echo 'NAGI_WALT_AVAIL=1'; else echo 'NAGI_WALT_AVAIL=0'; fi")
            appendLine("if [ \"\$WALT_TOTAL\" -gt 0 ] && [ \"\$WALT_COOL_CNT\" -eq \"\$WALT_TOTAL\" ]; then echo 'NAGI_WALT_COOL=1'; else echo 'NAGI_WALT_COOL=0'; fi")
            appendLine("echo 'NAGI_ALL_BEGIN'")
            appendLine("if _pm_all=\$(pm list packages --user 0 2>/dev/null); then printf '%s\\n' \"\$_pm_all\" | grep -E ${ShellRunner.shellQuote(pkgRegex)} || true; echo 'NAGI_ALL_OK=1'; else echo 'NAGI_ALL_OK=0'; fi")
            appendLine("echo 'NAGI_ALL_END'")
            appendLine("echo 'NAGI_DIS_BEGIN'")
            appendLine("if _pm_dis=\$(pm list packages -d --user 0 2>/dev/null); then printf '%s\\n' \"\$_pm_dis\" | grep -E ${ShellRunner.shellQuote(pkgRegex)} || true; echo 'NAGI_DIS_OK=1'; else echo 'NAGI_DIS_OK=0'; fi")
            appendLine("echo 'NAGI_DIS_END'")
        }.trimEnd()
    }

    internal fun parseHyperOsCoolDownProbe(
        lines: List<String>,
        kernelBootEnabled: Boolean,
        telemetryBootEnabled: Boolean = false,
    ): HyperOsCoolDownStatus {
        val logSilenced = lines.firstOrNull { it.startsWith("NAGI_LOG_SIL=") }
            ?.substringAfter('=')?.trim()?.toIntOrNull() ?: 0
        val misightRunning = lines.firstOrNull { it.startsWith("NAGI_MISIGHT=") }
            ?.substringAfter('=')?.trim().equals("running", ignoreCase = true) ||
            lines.firstOrNull { it.startsWith("NAGI_VMISIGHT=") }
                ?.substringAfter('=')?.trim().equals("running", ignoreCase = true)
        val misightPropDisabled = lines.firstOrNull { it.startsWith("NAGI_MISIGHT_PROP=") }
            ?.substringAfter('=')?.trim().equals("false", ignoreCase = true)
        val pageCluster = lines.firstOrNull { it.startsWith("NAGI_PC=") }
            ?.substringAfter('=')?.trim()?.toIntOrNull() ?: -1
        val bakExists = lines.firstOrNull { it.startsWith("NAGI_BAK=") }
            ?.substringAfter('=')?.trim() == "1"
        val waltAvail = lines.firstOrNull { it.startsWith("NAGI_WALT_AVAIL=") }
            ?.substringAfter('=')?.trim() == "1"
        val waltCool = lines.firstOrNull { it.startsWith("NAGI_WALT_COOL=") }
            ?.substringAfter('=')?.trim() == "1"

        fun slicePkgs(startTag: String, endTag: String): Set<String> {
            val s = lines.indexOf(startTag)
            val e = lines.indexOf(endTag)
            if (s < 0 || e <= s) return emptySet()
            return lines.subList(s + 1, e)
                .filter { it.trim().startsWith("package:") }
                .mapNotNull { it.trim().removePrefix("package:").takeIf(String::isNotBlank) }
                .toSet()
        }
        val pmOk = lines.any { it.trim() == "NAGI_ALL_OK=1" } && lines.any { it.trim() == "NAGI_DIS_OK=1" }
        val installed = slicePkgs("NAGI_ALL_BEGIN", "NAGI_ALL_END")
        val disabled = slicePkgs("NAGI_DIS_BEGIN", "NAGI_DIS_END")
        val telInstalled = HYPEROS_TELEMETRY_BLOAT_PKGS.count { it in installed }
        val telDisabled = HYPEROS_TELEMETRY_BLOAT_PKGS.count { it in installed && it in disabled }
        val icInstalled = HYPEROS_INTERCONNECT_AI_PKGS.count { it in installed }
        val icDisabled = HYPEROS_INTERCONNECT_AI_PKGS.count { it in installed && it in disabled }

        return HyperOsCoolDownStatus(
            logcatSilencedCount = logSilenced,
            logcatTotalCount = HYPEROS_NOISY_LOG_TAGS.size,
            telemetryDisabledCount = telDisabled,
            telemetryInstalledCount = telInstalled,
            misightNativeRunning = misightRunning,
            misightPropDisabled = misightPropDisabled,
            telemetryBootEnabled = telemetryBootEnabled,
            interconnectDisabledCount = icDisabled,
            interconnectInstalledCount = icInstalled,
            pageCluster = pageCluster,
            waltCoolActive = waltCool,
            waltAvailable = waltAvail,
            stockBackupExists = bakExists,
            kernelBootEnabled = kernelBootEnabled,
            lastError = if (pmOk) "" else "Package Manager query failed during cool-down probe.",
            loaded = true,
            rootProbed = true,
        )
    }

    suspend fun probeHyperOsCoolDown(
        context: Context,
        hasRoot: Boolean,
    ): HyperOsCoolDownStatus = withContext(Dispatchers.IO) {
        val bootEnabled = isKernelCoolDownBootEnabled(context)
        val telBootEnabled = isTelemetryCoolDownBootEnabled(context)
        if (!hasRoot) {
            return@withContext HyperOsCoolDownStatus(
                logcatTotalCount = HYPEROS_NOISY_LOG_TAGS.size,
                telemetryBootEnabled = telBootEnabled,
                kernelBootEnabled = bootEnabled,
                loaded = true,
                rootProbed = false,
            )
        }
        val (rc, lines) = ShellRunner.runRootCaptureChecked(
            script = buildProbeHyperOsCoolDownScript(),
            timeoutSeconds = 8L,
        )
        if (rc != 0 || lines.none { it.startsWith("NAGI_LOG_SIL=") }) {
            return@withContext HyperOsCoolDownStatus(
                logcatTotalCount = HYPEROS_NOISY_LOG_TAGS.size,
                telemetryBootEnabled = telBootEnabled,
                kernelBootEnabled = bootEnabled,
                lastError = "Cool-down probe failed (exit $rc). Check root access and refresh.",
                loaded = true,
                rootProbed = true,
            )
        }
        parseHyperOsCoolDownProbe(
            lines = lines,
            kernelBootEnabled = bootEnabled,
            telemetryBootEnabled = telBootEnabled,
        )
    }

    private suspend fun queryInstalledManagedPackages(targetList: List<String>): List<String>? {
        val pkgRegex = targetList.joinToString("|") { "^package:" + it.replace(".", "\\.") + "$" }
        val (rc, lines) = ShellRunner.runRootCaptureChecked(
            script = "if _pm_all=\$(pm list packages --user 0 2>/dev/null); then printf '%s\\n' \"\$_pm_all\" | grep -E ${ShellRunner.shellQuote(pkgRegex)} || true; echo 'NAGI_PM_OK=1'; else exit 1; fi",
            timeoutSeconds = 12L,
        )
        if (rc != 0 || lines.none { it.trim() == "NAGI_PM_OK=1" }) return null
        val installed = lines
            .filter { it.trim().startsWith("package:") }
            .mapNotNull { it.trim().removePrefix("package:").takeIf(String::isNotBlank) }
            .toSet()
        return targetList.filter { it in installed }
    }

    suspend fun setHyperOsLogcatSilenced(silence: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildHyperOsLogcatSilenceScript(silence),
            onLine = { out += it },
            timeoutSeconds = 10L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated HyperOS logcat tags." else "Logcat update failed (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun setHyperOsTelemetryFrozen(
        context: Context,
        freeze: Boolean,
        preQueriedAllPackages: Set<String>? = null,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val allManaged = if (preQueriedAllPackages != null) {
            preQueriedAllPackages
        } else {
            queryInstalledManagedPackages(HYPEROS_TELEMETRY_BLOAT_PKGS + LEGACY_GUARD_PROVIDER_PKG)?.toSet()
                ?: return@withContext false to "Root package query failed/timed out; aborted without changing misight."
        }
        val installed = HYPEROS_TELEMETRY_BLOAT_PKGS.filter { it in allManaged }
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildHyperOsBloatToggleScript(installed, freeze = freeze, stopNativeServices = true),
            onLine = { out += it },
            timeoutSeconds = 15L,
        )
        val ok = rc == 0
        var autoStartNote = ""
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!freeze) {
            setTelemetryCoolDownBootEnabled(context, false)
        } else if (ok && installed.isNotEmpty() && !sp.contains(KEY_COOLDOWN_TELEMETRY_BOOT)) {
            setTelemetryCoolDownBootEnabled(context, true)
            val (asOk, asMsg) = ensureHyperOsAutoStartAllowed(context)
            if (!asOk) autoStartNote = " ($asMsg)"
        }
        if (freeze && ok && installed.isNotEmpty() && LEGACY_GUARD_PROVIDER_PKG in allManaged) {
            // Re-enable guardprovider if disabled so MIUI APK verification stays intact.
            ShellRunner.runRootStreaming(
                buildHyperOsBloatToggleScript(listOf(LEGACY_GUARD_PROVIDER_PKG), freeze = false, stopNativeServices = false),
                {},
                timeoutSeconds = 8L,
            )
        }
        val baseMsg = out.lastOrNull { it.isNotBlank() } ?: if (ok) "Updated HyperOS telemetry daemons." else "Telemetry update failed (rc=$rc)."
        ok to (baseMsg + autoStartNote)
    }

    suspend fun setHyperOsInterconnectFrozen(
        freeze: Boolean,
        preQueriedAllPackages: Set<String>? = null,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val installed = if (preQueriedAllPackages != null) {
            HYPEROS_INTERCONNECT_AI_PKGS.filter { it in preQueriedAllPackages }
        } else {
            queryInstalledManagedPackages(HYPEROS_INTERCONNECT_AI_PKGS)
                ?: return@withContext false to "Root package query timed out."
        }
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildHyperOsBloatToggleScript(installed, freeze = freeze, stopNativeServices = false),
            onLine = { out += it },
            timeoutSeconds = 15L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated HyperOS interconnect apps." else "Interconnect update failed (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun setHyperOsKernelCoolDown(
        context: Context,
        enable: Boolean,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildHyperOsKernelCoolDownScript(enable),
            onLine = { out += it },
            timeoutSeconds = 8L,
        )
        var autoStartNote = ""
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!enable) {
            setKernelCoolDownBootEnabled(context, false)
        } else if (rc == 0 && !sp.contains(KEY_COOLDOWN_KERNEL_BOOT)) {
            setKernelCoolDownBootEnabled(context, true)
            val (asOk, asMsg) = ensureHyperOsAutoStartAllowed(context)
            if (!asOk) autoStartNote = " ($asMsg)"
        }
        val baseMsg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated ZRAM/WALT cool-down." else "Kernel cool-down failed (rc=$rc)."
        (rc == 0) to (baseMsg + autoStartNote)
    }

    suspend fun applySafeHyperOsCoolDown(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val (logOk, logMsg) = setHyperOsLogcatSilenced(true)
        val (telOk, telMsg) = setHyperOsTelemetryFrozen(context, true)
        val (kOk, kMsg) = setHyperOsKernelCoolDown(context, true)
        val parts = listOfNotNull(
            if (logOk) "Logcat" else null,
            if (telOk) "Telemetry" else null,
            if (kOk) "ZRAM/WALT" else null,
        )
        val ok = logOk && telOk && kOk
        val msg = if (ok) {
            "Safe Cool-Down applied (Logcat, Telemetry, ZRAM/WALT)."
        } else {
            val done = if (parts.isNotEmpty()) "Applied: ${parts.joinToString(", ")}. " else ""
            val err = listOfNotNull(
                if (!logOk) logMsg else null,
                if (!telOk) telMsg else null,
                if (!kOk) kMsg else null,
            ).firstOrNull().orEmpty()
            "${done}Warning: $err"
        }
        ok to msg
    }

    suspend fun restoreAllHyperOsCoolDown(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val allManaged = queryInstalledManagedPackages(
            HYPEROS_TELEMETRY_BLOAT_PKGS + HYPEROS_INTERCONNECT_AI_PKGS + LEGACY_GUARD_PROVIDER_PKG,
        )?.toSet()
        val (logOk, logMsg) = setHyperOsLogcatSilenced(false)
        val (telOk, telMsg) = if (allManaged != null) {
            setHyperOsTelemetryFrozen(context, false, preQueriedAllPackages = allManaged)
        } else {
            false to "Root package query failed/timed out; aborted without changing misight."
        }
        val (icOk, icMsg) = if (allManaged != null) {
            setHyperOsInterconnectFrozen(false, preQueriedAllPackages = allManaged)
        } else {
            false to "Root package query timed out."
        }
        // Re-enable guardprovider if disabled so MIUI APK verification stays intact.
        var guardOk = allManaged != null
        var guardMsg = if (allManaged == null) "guardprovider query failed" else ""
        if (allManaged != null && LEGACY_GUARD_PROVIDER_PKG in allManaged) {
            val gOut = mutableListOf<String>()
            val gRc = ShellRunner.runRootStreaming(
                buildHyperOsBloatToggleScript(listOf(LEGACY_GUARD_PROVIDER_PKG), freeze = false, stopNativeServices = false),
                { gOut += it },
                timeoutSeconds = 8L,
            )
            guardOk = gRc == 0
            if (!guardOk) guardMsg = gOut.lastOrNull { it.isNotBlank() } ?: "guardprovider restore failed (exit $gRc)"
        }
        val (kOk, kMsg) = setHyperOsKernelCoolDown(context, false)
        setTelemetryCoolDownBootEnabled(context, false)
        setKernelCoolDownBootEnabled(context, false)
        val ok = logOk && telOk && icOk && guardOk && kOk
        if (ok) {
            true to "Restored HyperOS cool-down settings to stock."
        } else {
            val firstErr = listOfNotNull(
                if (!logOk) logMsg else null,
                if (!telOk) telMsg else null,
                if (!icOk) icMsg else null,
                if (!guardOk) guardMsg else null,
                if (!kOk) kMsg else null,
            ).firstOrNull { it.isNotBlank() } ?: "unknown error"
            false to "Restore completed with warnings: $firstErr"
        }
    }

    internal fun buildProbeSecurityCenterScript(): String {
        val qSc = ShellRunner.shellQuote(SECURITY_CENTER_PKG)
        val scopedDumpCmd = buildScopedPackageDumpShellCmd(SECURITY_CENTER_PKG)
        return buildString {
            appendLine("if pm path $qSc >/dev/null 2>&1; then echo 'NAGI_SC_INST=1'; else echo 'NAGI_SC_INST=0'; exit 0; fi")
            appendLine("_dump=\$($scopedDumpCmd)")
            appendLine("echo \"NAGI_SC_VER=\$(printf '%s\\n' \"\$_dump\" | grep -m1 'versionName=' | sed 's/.*versionName=//')\"")
            appendLine("echo \"NAGI_SC_AD=\$(settings get global passport_ad_status 2>/dev/null)\"")
            appendLine("echo \"NAGI_SC_GPU=\$(settings get global GPUTUNER_SWITCH 2>/dev/null)\"")
            appendLine("echo \"NAGI_SC_VIS=\$(settings get global gamebooster_vision_enhance_default_switch 2>/dev/null)\"")
            appendLine("echo 'NAGI_SC_DUMP_BEGIN'")
            appendLine("printf '%s\\n' \"\$_dump\"")
            appendLine("echo 'NAGI_SC_DUMP_END'")
        }.trimEnd()
    }

    internal fun parseSecurityCenterProbe(
        lines: List<String>,
        telemetryComponents: List<String> = SECURITY_CENTER_TELEMETRY_COMPONENTS,
    ): HyperOsSecurityCenterStatus {
        val installed = lines.firstOrNull { it.startsWith("NAGI_SC_INST=") }
            ?.substringAfter('=')?.trim() == "1"
        if (!installed) {
            return HyperOsSecurityCenterStatus(
                installed = false,
                telemetryTotalCount = telemetryComponents.size,
                loaded = true,
                rootProbed = true,
            )
        }
        val ver = lines.firstOrNull { it.startsWith("NAGI_SC_VER=") }
            ?.substringAfter('=')?.trim().orEmpty()
        val adVal = lines.firstOrNull { it.startsWith("NAGI_SC_AD=") }
            ?.substringAfter('=')?.trim().orEmpty()
        val gpuVal = lines.firstOrNull { it.startsWith("NAGI_SC_GPU=") }
            ?.substringAfter('=')?.trim().orEmpty()
        val visVal = lines.firstOrNull { it.startsWith("NAGI_SC_VIS=") }
            ?.substringAfter('=')?.trim().orEmpty()

        val s = lines.indexOf("NAGI_SC_DUMP_BEGIN")
        val e = lines.indexOf("NAGI_SC_DUMP_END")
        val dumpSlice = if (s >= 0 && e > s) lines.subList(s + 1, e) else emptyList()
        val disabled = parseComponentSection(dumpSlice, SECURITY_CENTER_PKG, "disabledComponents:")
        val enabled = parseComponentSection(dumpSlice, SECURITY_CENTER_PKG, "enabledComponents:")

        fun matchesSet(set: Set<String>, fullComp: String): Boolean {
            val bare = fullComp.substringAfter('/')
            return fullComp in set || bare in set || "$SECURITY_CENTER_PKG/$bare" in set
        }

        val telDisabled = telemetryComponents.count { matchesSet(disabled, it) }
        val beautyDisabled = matchesSet(disabled, SECURITY_CENTER_BEAUTY_COMPONENT)
        val wildEnabled = matchesSet(enabled, SECURITY_CENTER_WILD_TILE_COMPONENT) &&
            !matchesSet(disabled, SECURITY_CENTER_WILD_TILE_COMPONENT)

        return HyperOsSecurityCenterStatus(
            installed = true,
            versionName = ver,
            telemetryDisabledCount = telDisabled,
            telemetryTotalCount = telemetryComponents.size,
            passportAdDisabled = adVal.equals("OFF", ignoreCase = true) || adVal == "0",
            beautyServiceDisabled = beautyDisabled,
            gpuTunerEnabled = gpuVal.equals("true", ignoreCase = true) || gpuVal == "1",
            wildModeTileEnabled = wildEnabled,
            visionEnhanceDefaultEnabled = visVal == "1" || visVal.equals("true", ignoreCase = true),
            loaded = true,
            rootProbed = true,
        )
    }

    fun buildSecurityCenterTelemetryScript(
        silence: Boolean,
        telemetryComponents: List<String> = SECURITY_CENTER_TELEMETRY_COMPONENTS,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        telemetryComponents.forEach { comp ->
            val qComp = ShellRunner.shellQuote(comp)
            if (silence) {
                sb.appendLine("if pm disable $qComp >/dev/null 2>&1 || pm disable-user --user 0 $qComp >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
            } else {
                sb.appendLine("if pm enable $qComp >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
            }
        }
        if (silence) {
            sb.appendTrackedCmd("settings put global passport_ad_status OFF")
            sb.appendTrackedCmd("settings put secure upload_debug_log_pref 0")
        } else {
            sb.appendTrackedCmd("settings put global passport_ad_status ON")
            sb.appendTrackedCmd("settings put secure upload_debug_log_pref 1")
        }
        sb.appendTrackedFooter(
            successMsg = if (silence) {
                "Silenced $SECURITY_CENTER_PKG telemetry (${telemetryComponents.size} components) and passport ads."
            } else {
                "Restored $SECURITY_CENTER_PKG telemetry components and passport ad flag."
            },
            failMsg = "Failed to update $SECURITY_CENTER_PKG telemetry state.",
        )
        return sb.toString().trim()
    }

    fun buildSecurityCenterBeautyScript(disable: Boolean): String {
        val qComp = ShellRunner.shellQuote(SECURITY_CENTER_BEAUTY_COMPONENT)
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        if (disable) {
            sb.appendLine("if pm disable $qComp >/dev/null 2>&1 || pm disable-user --user 0 $qComp >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); fi")
            sb.appendLine("am stopservice $qComp >/dev/null 2>&1 || true")
        } else {
            sb.appendLine("if pm enable $qComp >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); fi")
        }
        sb.appendTrackedFooter(
            successMsg = if (disable) "Disabled BeautyService in Security Center." else "Restored BeautyService to stock.",
            failMsg = "Failed to toggle BeautyService.",
        )
        return sb.toString().trim()
    }

    fun buildSecurityCenterGameToggleScript(
        gpuTuner: Boolean? = null,
        wildModeTile: Boolean? = null,
        visionEnhance: Boolean? = null,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        gpuTuner?.let { on ->
            sb.appendTrackedCmd("settings put global GPUTUNER_SWITCH ${if (on) "true" else "false"}")
        }
        wildModeTile?.let { on ->
            val qWild = ShellRunner.shellQuote(SECURITY_CENTER_WILD_TILE_COMPONENT)
            val action = if (on) "enable" else "disable"
            sb.appendLine("if pm $action $qWild >/dev/null 2>&1; then OK=\$((OK+1)); else FAIL=\$((FAIL+1)); fi")
        }
        visionEnhance?.let { on ->
            sb.appendTrackedCmd("settings put global gamebooster_vision_enhance_default_switch ${if (on) "1" else "0"}")
        }
        sb.appendTrackedFooter(
            successMsg = "Updated HyperOS Game Turbo / Performance setting.",
            failMsg = "Failed to update HyperOS Game Turbo / Performance setting.",
        )
        return sb.toString().trim()
    }

    fun buildSecurityCenterRestoreStockScript(
        telemetryComponents: List<String> = SECURITY_CENTER_TELEMETRY_COMPONENTS,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("OK=0; FAIL=0; PM_OK=0; PM_FAIL=0; PM_DIS_OK=0; PM_DIS_FAIL=0")
        telemetryComponents.forEach { comp ->
            val qComp = ShellRunner.shellQuote(comp)
            sb.appendLine("if pm enable $qComp >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
        }
        sb.appendTrackedCmd("settings put global passport_ad_status ON")
        sb.appendTrackedCmd("settings put secure upload_debug_log_pref 1")
        val qBeauty = ShellRunner.shellQuote(SECURITY_CENTER_BEAUTY_COMPONENT)
        sb.appendLine("if pm enable $qBeauty >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
        val qWild = ShellRunner.shellQuote(SECURITY_CENTER_WILD_TILE_COMPONENT)
        sb.appendLine("if pm disable $qWild >/dev/null 2>&1; then OK=\$((OK+1)); PM_OK=\$((PM_OK+1)); else FAIL=\$((FAIL+1)); PM_FAIL=\$((PM_FAIL+1)); fi")
        sb.appendTrackedCmd("settings put global gamebooster_vision_enhance_default_switch 0")
        sb.appendTrackedFooter(
            successMsg = "Restored $SECURITY_CENTER_PKG settings to stock.",
            failMsg = "Failed to restore $SECURITY_CENTER_PKG settings.",
        )
        return sb.toString().trim()
    }

    suspend fun probeSecurityCenter(
        context: Context,
        hasRoot: Boolean,
    ): HyperOsSecurityCenterStatus = withContext(Dispatchers.IO) {
        val installedPm = runCatching {
            context.packageManager.getPackageInfo(SECURITY_CENTER_PKG, 0)
            true
        }.getOrDefault(false)
        val scComponents = if (installedPm) {
            resolveInstalledComponents(context, SECURITY_CENTER_PKG, SECURITY_CENTER_TELEMETRY_COMPONENTS)
        } else {
            SECURITY_CENTER_TELEMETRY_COMPONENTS
        }
        resolvedSecurityCenterTelemetry = scComponents
        if (!hasRoot) {
            return@withContext HyperOsSecurityCenterStatus(
                installed = installedPm,
                telemetryTotalCount = scComponents.size,
                loaded = true,
                rootProbed = false,
            )
        }
        val (rc, lines) = ShellRunner.runRootCaptureChecked(
            script = buildProbeSecurityCenterScript(),
            timeoutSeconds = 10L,
        )
        if (rc != 0 || lines.none { it.startsWith("NAGI_SC_INST=") }) {
            val (fallbackInst, verName) = readInstalledPackageVersion(context, SECURITY_CENTER_PKG)
            return@withContext HyperOsSecurityCenterStatus(
                installed = fallbackInst,
                versionName = verName,
                telemetryTotalCount = scComponents.size,
                lastError = "Security Center probe failed (exit $rc). Check root access and refresh.",
                loaded = true,
                rootProbed = true,
            )
        }
        parseSecurityCenterProbe(lines, telemetryComponents = scComponents)
    }

    suspend fun setSecurityCenterTelemetrySilenced(silence: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterTelemetryScript(
                silence = silence,
                telemetryComponents = resolvedSecurityCenterTelemetry ?: SECURITY_CENTER_TELEMETRY_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 15L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated Security Center telemetry." else "Security Center update failed (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun setSecurityCenterBeautyDisabled(disable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterBeautyScript(disable),
            onLine = { out += it },
            timeoutSeconds = 10L,
        )
        val msg = out.lastOrNull { it.isNotBlank() } ?: if (rc == 0) "Updated BeautyService." else "BeautyService toggle failed (rc=$rc)."
        (rc == 0) to msg
    }

    suspend fun setSecurityCenterGpuTuner(enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterGameToggleScript(gpuTuner = enable),
            onLine = { out += it },
            timeoutSeconds = 6L,
        )
        val msg = if (rc == 0) "GPU Tuner ${if (enable) "enabled" else "disabled"}." else (out.lastOrNull { it.isNotBlank() } ?: "Failed (rc=$rc).")
        (rc == 0) to msg
    }

    suspend fun setSecurityCenterWildModeTile(enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterGameToggleScript(wildModeTile = enable),
            onLine = { out += it },
            timeoutSeconds = 8L,
        )
        val msg = if (rc == 0) "Performance Wild Mode tile ${if (enable) "unlocked" else "restored to stock"}." else (out.lastOrNull { it.isNotBlank() } ?: "Failed (rc=$rc).")
        (rc == 0) to msg
    }

    suspend fun setSecurityCenterVisionEnhance(enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterGameToggleScript(visionEnhance = enable),
            onLine = { out += it },
            timeoutSeconds = 6L,
        )
        val msg = if (rc == 0) "Game Turbo enhanced visuals default ${if (enable) "enabled" else "disabled"}." else (out.lastOrNull { it.isNotBlank() } ?: "Failed (rc=$rc).")
        (rc == 0) to msg
    }

    suspend fun restoreSecurityCenterStock(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val rc = ShellRunner.runRootStreaming(
            script = buildSecurityCenterRestoreStockScript(
                telemetryComponents = resolvedSecurityCenterTelemetry ?: SECURITY_CENTER_TELEMETRY_COMPONENTS,
            ),
            onLine = { out += it },
            timeoutSeconds = 20L,
        )
        (rc == 0) to if (rc == 0) "Restored Security Center settings to stock." else (out.lastOrNull { it.isNotBlank() } ?: "Restore finished with warnings (rc=$rc).")
    }
}
