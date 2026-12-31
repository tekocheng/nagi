package com.dev.nagi

import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.hyperos.JoyoseOptimizerEngine
import com.dev.nagi.data.shell.ShizukuBridge
import com.dev.nagi.ui.NagiViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
