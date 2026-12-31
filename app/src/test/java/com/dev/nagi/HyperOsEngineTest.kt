package com.dev.nagi

import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.hyperos.JoyoseOptimizerEngine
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
}
