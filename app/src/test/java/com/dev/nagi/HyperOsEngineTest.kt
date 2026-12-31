package com.dev.nagi

import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.hyperos.JoyoseOptimizerEngine
import com.dev.nagi.data.shell.ShizukuBridge
import com.dev.nagi.data.updater.AppUpdater
import com.dev.nagi.data.updater.GitHubReleaseInfo
import com.dev.nagi.data.updater.ReleaseAsset
import com.dev.nagi.data.updater.UpdateChannel
import com.dev.nagi.ui.NagiViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperOsEngineTest {

    @Test
    fun daemonStartupJobsAreProtectedFromTelemetrySilencing() {
        val script = HyperOsSuiteEngine.buildDaemonScript(silenceTelemetry = true)
        for (jobComp in HyperOsSuiteEngine.DAEMON_STARTUP_JOB_COMPONENTS) {
            assertFalse("Protected startup JobService must never be disabled: $jobComp", script.contains("pm disable '$jobComp'"))
        }
    }

    @Test
    fun managedAdPackageAllowlistBlocksArbitraryPackages() {
        assertTrue(HyperOsSuiteEngine.isSafeManagedAdPackage(HyperOsSuiteEngine.MSA_GLOBAL_PKG))
        assertFalse(HyperOsSuiteEngine.isSafeManagedAdPackage("com.android.settings"))
        assertFalse(HyperOsSuiteEngine.isSafeManagedAdPackage("com.miui.msa.global;rm -rf /"))
    }

    @Test
    fun joyoseConfigNameValidationAndCooldownBackupPathUseNagiNamespace() {
        assertTrue(JoyoseOptimizerEngine.isValidConfigName("booster_config"))
        assertFalse(JoyoseOptimizerEngine.isValidConfigName("../evil"))
        assertEquals("/data/adb/nagi/joyose", JoyoseOptimizerEngine.BACKUP_DIR)
        assertEquals("/data/adb/nagi/hyperos_cooldown_stock.env", HyperOsSuiteEngine.COOLDOWN_STOCK_BACKUP_FILE)
    }

    @Test
    fun telemetryBootDoesNotFallBackWhenKeyUnset() {
        assertFalse(HyperOsSuiteEngine.resolveTelemetryBootEnabled(hasExplicitKey = false, explicitValue = true))
        assertFalse(HyperOsSuiteEngine.resolveTelemetryBootEnabled(hasExplicitKey = true, explicitValue = false))
        assertTrue(HyperOsSuiteEngine.resolveTelemetryBootEnabled(hasExplicitKey = true, explicitValue = true))
    }

    @Test
    fun privateDnsRestorePreservesCustomHostnameOrOff() {
        val customCmds = HyperOsSuiteEngine.buildPrivateDnsRestoreCommands("hostname", "dns.quad9.net")
        assertTrue(customCmds.any { it.contains("dns.quad9.net") })
        assertTrue(customCmds.any { it.contains("private_dns_mode hostname") })

        val offCmds = HyperOsSuiteEngine.buildPrivateDnsRestoreCommands("off", "")
        assertTrue(offCmds.any { it.contains("private_dns_mode off") })

        val adGuardMatch = HyperOsSuiteEngine.buildPrivateDnsRestoreCommands("hostname", HyperOsSuiteEngine.ADGUARD_DNS_HOST)
        assertTrue(adGuardMatch.any { it.contains("opportunistic") })

        assertTrue(NagiViewModel.isAdGuardActive("hostname", "dns.adguard-dns.com"))
        assertFalse(NagiViewModel.isAdGuardActive("hostname", "family.adguard-dns.com"))
    }

    @Test
    fun scopedRestoresDoNotClobberOtherTabs() {
        val scRestore = HyperOsSuiteEngine.buildSecurityCenterRestoreStockScript()
        assertFalse(scRestore.contains("personalized_ad_enabled"))
        assertFalse(scRestore.contains("upload_log_pref"))

        val msaRestore = HyperOsSuiteEngine.buildMsaRestoreAllScript(emptyList(), hasRoot = false)
        assertFalse(msaRestore.contains("upload_log_pref"))
    }

    @Test
    fun kernelCoolDownScriptRequiresAtLeastOneWriteAndProtectsUmask() {
        val enableScript = HyperOsSuiteEngine.buildHyperOsKernelCoolDownScript(enable = true)
        assertTrue(enableScript.indexOf("umask 077") < enableScript.indexOf("mkdir -p /data/adb/nagi"))
        assertTrue(enableScript.contains("if [ \"\$OK\" -eq 0 ]; then"))
    }

    @Test
    fun bloatToggleScriptFlattensErrorsAndFailsOnNativeStopError() {
        val script = HyperOsSuiteEngine.buildHyperOsBloatToggleScript(
            packages = listOf("com.miui.analytics"),
            freeze = true,
            stopNativeServices = true,
        )
        assertTrue(script.contains("head -n1 | tr '\\r\\n' '  '"))
        assertTrue(script.contains("Native service error:"))
    }

    @Test
    fun joyosePatchPreservesNonCurveDynamicFpsAndUsesTargetVersion() {
        val raw = """{"header":{"version":100},"game_booster":{"dynamic_fps":"10:120,38:90","dynamic_fps_enabled":true,"scale_app_enable":true}}"""
        val patch = JoyoseOptimizerEngine.presetToPatch(com.dev.nagi.data.hyperos.JoyosePreset.GAMING_UNLOCK)
        val patched = JoyoseOptimizerEngine.patchBoosterParamsJson(raw, patch, targetVersion = 3000000000L).getOrThrow()
        assertTrue(patched.contains("\"version\":3000000000"))
        assertTrue(patched.contains("\"dynamic_fps\":\"10:120\""))
        assertTrue(patched.contains("\"dynamic_fps_enabled\":true"))
        assertTrue(patched.contains("\"scale_app_enable\":false"))
        assertFalse(JoyoseOptimizerEngine.isEffectivelyEmptyBoosterParams("""{"other_key":1}"""))
        assertTrue(JoyoseOptimizerEngine.isEffectivelyEmptyBoosterParams("{}"))
    }

    @Test
    fun securityCenterProbeParsesSingleDumpAndStopsAtPermissionHeaders() {
        val lines = listOf(
            "NAGI_SC_INST=1",
            "NAGI_SC_VER=10.0.1",
            "NAGI_SC_AD=OFF",
            "NAGI_SC_GPU=true",
            "NAGI_SC_VIS=0",
            "NAGI_SC_DUMP_BEGIN",
            "Packages:",
            "  User 0: installed=true",
            "    disabledComponents:",
            "      com.miui.gamebooster.beauty.BeautyService",
            "      io.appmetrica.analytics.internal.AppMetricaService",
            "    runtime permissions:",
            "      android.permission.CAMERA: granted=true",
            "    enabledComponents:",
            "      com.miui.powercenter.powersaver.PerformanceWildModeTileService",
            "NAGI_SC_DUMP_END",
        )
        val parsed = HyperOsSuiteEngine.parseSecurityCenterProbe(lines)
        assertTrue(parsed.installed)
        assertEquals("10.0.1", parsed.versionName)
        assertTrue(parsed.passportAdDisabled)
        assertTrue(parsed.beautyServiceDisabled)
        assertTrue(parsed.wildModeTileEnabled)
        assertEquals(1, parsed.telemetryDisabledCount)
    }

    @Test
    fun shizukuEnvelopeRequiresRcPrefix() {
        val ok = ShizukuBridge.parseCommandEnvelope("RC:0\nhello")
        assertEquals(0, ok.exitCode)
        assertEquals(listOf("hello"), ok.lines)

        val bad = ShizukuBridge.parseCommandEnvelope("raw error line")
        assertEquals(1, bad.exitCode)
        assertEquals(listOf("raw error line"), bad.lines)
    }

    @Test
    fun coolDownProbeReportsPmFailureAndParsesSuccess() {
        val okLines = listOf(
            "NAGI_LOG_SIL=13",
            "NAGI_MISIGHT=stopped",
            "NAGI_VMISIGHT=",
            "NAGI_MISIGHT_PROP=false",
            "NAGI_PC=0",
            "NAGI_BAK=1",
            "NAGI_WALT_AVAIL=1",
            "NAGI_WALT_COOL=1",
            "NAGI_ALL_BEGIN",
            "package:com.miui.analytics",
            "NAGI_ALL_OK=1",
            "NAGI_ALL_END",
            "NAGI_DIS_BEGIN",
            "package:com.miui.analytics",
            "NAGI_DIS_OK=1",
            "NAGI_DIS_END",
        )
        val ok = HyperOsSuiteEngine.parseHyperOsCoolDownProbe(okLines, kernelBootEnabled = true, telemetryBootEnabled = false)
        assertEquals("", ok.lastError)
        assertEquals(1, ok.telemetryInstalledCount)
        assertEquals(1, ok.telemetryDisabledCount)
        assertTrue(ok.isKernelCoolActive)
        assertFalse(ok.telemetryBootEnabled)

        val failLines = okLines.map { if (it == "NAGI_ALL_OK=1") "NAGI_ALL_OK=0" else it }
        val failed = HyperOsSuiteEngine.parseHyperOsCoolDownProbe(failLines, kernelBootEnabled = false)
        assertTrue(failed.lastError.isNotBlank())
    }

    @Test
    fun mergeHyperOsCloudEntriesPrefersSmartPOverrideOnTieOrNewer() {
        val cloud = listOf(
            JoyoseOptimizerEngine.ParsedCloudConfigEntry(
                configName = "booster_config",
                groupName = "booster_config",
                enabled = true,
                version = 100L,
                paramsJson = """{"a":1}""",
            ),
            JoyoseOptimizerEngine.ParsedCloudConfigEntry(
                configName = "other_cfg",
                groupName = "other_cfg",
                enabled = true,
                version = 200L,
                paramsJson = """{"b":2}""",
            ),
        )
        val smartP = listOf(
            JoyoseOptimizerEngine.ParsedCloudConfigEntry(
                configName = "booster_config",
                groupName = "booster_config",
                enabled = false,
                version = 100L,
                paramsJson = """{"a":2}""",
            ),
        )
        val merged = JoyoseOptimizerEngine.mergeHyperOsCloudEntries(smartP, cloud)
        assertEquals(2, merged.size)
        val booster = merged.first { it.configName == "booster_config" }
        assertTrue(booster.fromSmartPOverride)
        assertFalse(booster.enabled)
        assertEquals("""{"a":2}""", booster.paramsJson)
        assertTrue(merged.any { it.configName == "other_cfg" && !it.fromSmartPOverride })
    }

    @Test
    fun parseDisabledComponentsStopsAtPermissionHeadersAndUser10() {
        val dump = listOf(
            "Packages:",
            "  User 0: installed=true enabled=3",
            "    disabledComponents:",
            "      com.miui.systemAdSolution.splashscreen.SplashScreenService",
            "    install permissions:",
            "      android.permission.INTERNET: granted=true",
            "    enabledComponents:",
            "      com.example.EnabledOnly",
            "  User 10: installed=true enabled=0",
            "    disabledComponents:",
            "      com.wrong.User10Service",
        )
        val disabled = HyperOsSuiteEngine.parseDisabledComponentNames(dump, HyperOsSuiteEngine.MSA_GLOBAL_PKG)
        assertTrue("com.miui.systemAdSolution.splashscreen.SplashScreenService" in disabled)
        assertFalse("com.example.EnabledOnly" in disabled)
        assertFalse("com.wrong.User10Service" in disabled)
        assertFalse(disabled.any { it.contains("INTERNET") })

        val cmd = HyperOsSuiteEngine.buildScopedPackageDumpShellCmd(HyperOsSuiteEngine.MSA_GLOBAL_PKG)
        assertTrue(cmd.contains("disabledComponents|enabledComponents"))
        assertTrue(cmd.contains("User [1-9][0-9]*:"))
    }

    @Test
    fun updaterParsesVersionsAndOrdersCiBelowStable() {
        val v101 = AppUpdater.parseVersion("v1.0.1")!!
        val ci1 = AppUpdater.parseVersion("1.0.2-ci.1.abc1234")!!
        val ci2 = AppUpdater.parseVersion("v1.0.2-ci.2.def5678")!!
        val v102 = AppUpdater.parseVersion("1.0.2")!!
        assertTrue(v101 < ci1)
        assertTrue(ci1 < ci2)
        assertTrue(ci2 < v102)
        assertNull(AppUpdater.parseVersion("1.0.2-debug"))
        assertNull(AppUpdater.parseVersion("invalid"))
    }

    @Test
    fun updaterSelectsBestReleaseAndValidatesUrlsAndSha() {
        val sha = "A".repeat(64)
        assertEquals("a".repeat(64), AppUpdater.parseSha256Hex("$sha  nagi-release.apk\n"))
        assertNull(AppUpdater.parseSha256Hex("not-a-sha256"))

        assertTrue(AppUpdater.isAllowedUrl("https://api.github.com/repos/tekocheng/nagi/releases?per_page=15", isApi = true))
        assertFalse(AppUpdater.isAllowedUrl("https://api.github.com/repos/other/nagi/releases", isApi = true))
        assertTrue(AppUpdater.isAllowedUrl("https://github.com/tekocheng/nagi/releases/download/v1.0.2/nagi.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://objects.githubusercontent.com/blob", isApi = false, initialHop = true))
        assertTrue(AppUpdater.isAllowedUrl("https://objects.githubusercontent.com/blob", isApi = false, initialHop = false))
        assertFalse(AppUpdater.isAllowedUrl("http://github.com/tekocheng/nagi/releases/download/v1.0.2/nagi.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://github.com:8443/tekocheng/nagi/releases/download/v1.0.2/nagi.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://user@github.com/tekocheng/nagi/releases/download/v1.0.2/nagi.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://evil.example/nagi.apk", isApi = false, initialHop = false))
        assertFalse(AppUpdater.isAllowedUrl("https://github.com/tekocheng/nagi/releases/download/../../other/repo/releases/download/v1/evil.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://github.com/tekocheng/nagi/releases/download/%2e%2e/other/repo/x.apk", isApi = false, initialHop = true))
        assertFalse(AppUpdater.isAllowedUrl("https://api.github.com/repos/tekocheng/nagi/../../other/repo/releases", isApi = true))
        assertFalse(AppUpdater.isAllowedUrl("https://github.com/tekocheng/nagi/releases/download/v1%2f..%2fevil.apk", isApi = false, initialHop = true))

        val single = AppUpdater.parseReleasesJson("""{"tag_name":"v1.0.2","name":"Nagi 1.0.2","body":"notes","prerelease":false,"draft":false,"assets":[]}""", singleObject = true)
        assertEquals(1, single.size)
        assertEquals("v1.0.2", single[0].tagName)

        // Security Center telemetry toggle respects subset of installed components.
        val subset = listOf("${HyperOsSuiteEngine.SECURITY_CENTER_PKG}/io.appmetrica.analytics.internal.AppMetricaService")
        val scLines = listOf(
            "NAGI_SC_INST=1",
            "NAGI_SC_VER=10.0.1",
            "NAGI_SC_AD=OFF",
            "NAGI_SC_DUMP_BEGIN",
            "Packages:",
            "  User 0: installed=true",
            "    disabledComponents:",
            "      io.appmetrica.analytics.internal.AppMetricaService",
            "NAGI_SC_DUMP_END",
        )
        val scStatus = HyperOsSuiteEngine.parseSecurityCenterProbe(scLines, telemetryComponents = subset)
        assertEquals(1, scStatus.telemetryTotalCount)
        assertTrue(scStatus.isTelemetrySilenced)
        assertTrue(HyperOsSuiteEngine.buildSecurityCenterTelemetryScript(true, subset).contains("(1 components)"))

        // Shell quoting escapes embedded single quotes.
        assertEquals("'a'\\''b'", com.dev.nagi.data.shell.ShellRunner.shellQuote("a'b"))

        fun rel(tag: String, prerelease: Boolean, draft: Boolean = false, withSha: Boolean = true, host: String = "github.com/tekocheng/nagi/releases/download"): GitHubReleaseInfo {
            val apkName = "nagi-$tag-release.apk"
            val assets = mutableListOf(ReleaseAsset(apkName, "https://$host/$tag/$apkName", 1024L))
            if (withSha) assets += ReleaseAsset("$apkName.sha256", "https://$host/$tag/$apkName.sha256", 80L)
            return GitHubReleaseInfo(tag, "Nagi $tag", "notes", prerelease, draft, assets)
        }

        val onlyCi = listOf(
            rel("v1.0.2-ci.1.abc1234", prerelease = true),
            rel("v1.0.2-ci.2.def5678", prerelease = true),
            rel("v1.0.3", prerelease = false, draft = true),
            rel("v1.0.4", prerelease = false, withSha = false),
            rel("v1.0.5", prerelease = false, host = "evil.example/dl"),
        )
        assertNull(AppUpdater.selectBestUpdate(onlyCi, UpdateChannel.STABLE, "1.0.1"))
        assertEquals("v1.0.2-ci.2.def5678", AppUpdater.selectBestUpdate(onlyCi, UpdateChannel.CI, "1.0.1")?.tagName)

        val withStable = onlyCi + rel("v1.0.2", prerelease = false)
        assertEquals("v1.0.2", AppUpdater.selectBestUpdate(withStable, UpdateChannel.STABLE, "1.0.1")?.tagName)
        assertEquals("v1.0.2", AppUpdater.selectBestUpdate(withStable, UpdateChannel.CI, "1.0.2-ci.1.abc1234")?.tagName)
    }
}
