package com.dev.nagi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperPreset
import com.dev.nagi.data.hyperos.JoyosePreset
import com.dev.nagi.data.shell.ShizukuStatus
import java.util.Locale

@Composable
fun NagiScreen(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    val isDark = state.darkTheme ?: isSystemInDarkTheme()
    val scroll = rememberScrollState()
    var logExpanded by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .safeDrawingPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Nagi",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (state.checkingAccess) "Checking shell access..." else "HyperOS Suite · ${state.privilege.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { vm.refreshAll(forceRootProbe = true) },
                        enabled = !state.loading && !state.busy,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh status",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.toggleTheme(isDark) }) {
                        Icon(
                            imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = if (isDark) "Switch to light theme" else "Switch to dark theme",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (state.loading || state.busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                NagiTab.entries.forEach { tab ->
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { vm.selectTab(tab) },
                        text = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!state.checkingAccess && !state.privilege.hasShell) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Privileged access needed", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Joyose, PowerKeeper, Daemon, and Cool-Down require Root. MSA ad blocking works with Root or Shizuku.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (state.shizukuStatus == ShizukuStatus.UNAUTHORIZED) {
                                    Button(onClick = { vm.requestShizukuPermission() }) { Text("Authorize Shizuku") }
                                }
                                OutlinedButton(onClick = { vm.refreshAll(forceRootProbe = true) }) { Text("Recheck") }
                            }
                        }
                    }
                }

                if (state.banner.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (state.isBannerError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = state.banner,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.isBannerError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                when (state.activeTab) {
                    NagiTab.JOYOSE -> JoyoseTabContent(state, vm)
                    NagiTab.POWER -> PowerTabContent(state, vm)
                    NagiTab.DAEMON -> DaemonTabContent(state, vm)
                    NagiTab.ADS -> AdsTabContent(state, vm)
                }

                if (state.logLines.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { logExpanded = !logExpanded }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Action log (${state.logLines.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { vm.clearLog() }) { Text("Clear") }
                                Icon(
                                    imageVector = if (logExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (logExpanded) "Collapse log" else "Expand log",
                                )
                            }
                        }
                        AnimatedVisibility(visible = logExpanded) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = state.logLines.joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun JoyoseTabContent(state: NagiUiState, vm: NagiViewModel) {
    val j = state.joyose
    val enabled = state.privilege.hasRoot && !state.busy

    StatusBlock(
        title = "Joyose Optimizer",
        statusLine = when {
            !j.loaded -> "Loading Joyose status..."
            !j.installed -> "com.xiaomi.joyose is not installed on this ROM."
            !state.privilege.hasRoot -> "Installed (${j.versionName.ifBlank { "unknown" }}). Root required to inspect DB."
            j.lastError.isNotBlank() -> j.lastError
            else -> "${j.detectedMode.label} · ${j.dbSourceLabel.ifBlank { j.dbPath.substringAfterLast('/') }} · ${j.rows.size} row(s)"
        },
        isError = j.lastError.isNotBlank(),
    )

    if (j.installed) {
        if (j.booster.rowPresent) {
            val fpsText = j.booster.dynamicFps.ifBlank { "unset" }
            Text(
                text = "booster_config v${j.booster.version} · dynamic_fps=$fpsText · tracked games=${j.booster.trackedGamesCount}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("In-place presets", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            JoyosePreset.entries.forEach { preset ->
                OutlinedButton(
                    onClick = { vm.applyJoyosePreset(preset) },
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(preset.label, fontWeight = FontWeight.Medium)
                        Text(
                            preset.tagline,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        ToggleRow(
            title = "Lock cloud auto-sync",
            subtitle = "Disables CloudServerReceiver and JoyoseJobScheduleService so Xiaomi cloud does not overwrite patches.",
            checked = j.isSyncComponentLocked,
            enabled = enabled,
            onCheckedChange = { vm.setJoyoseSyncLocked(it) },
        )

        ToggleRow(
            title = "Read-only DB lock (0444)",
            subtitle = "Skipped on HyperOS 3 SmartP.db to avoid crashing SmartOpService.",
            checked = j.dbReadOnlyLocked,
            enabled = enabled,
            onCheckedChange = { vm.setJoyoseDbReadOnly(it) },
        )

        Button(
            onClick = { vm.restoreJoyoseStock() },
            enabled = enabled && j.backupExists,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(if (j.backupExists) "Restore Stock Backup & Unlock Sync" else "No Stock Backup Saved Yet")
        }
    }
}

@Composable
private fun PowerTabContent(state: NagiUiState, vm: NagiViewModel) {
    val pk = state.powerKeeper
    val cd = state.coolDown
    val enabled = state.privilege.hasRoot && !state.busy

    StatusBlock(
        title = "PowerKeeper",
        statusLine = when {
            !pk.loaded -> "Loading PowerKeeper status..."
            !pk.installed -> "com.miui.powerkeeper is not installed on this ROM."
            !state.privilege.hasRoot -> "Installed (${pk.versionName.ifBlank { "unknown" }}). Root required."
            pk.lastError.isNotBlank() -> pk.lastError
            else -> "${pk.mode.label} · telemetry ${pk.telemetryDisabledCount}/${pk.telemetryTotalCount} · killers ${pk.killerDisabledCount}/${pk.killerTotalCount}"
        },
        isError = pk.lastError.isNotBlank(),
    )

    if (pk.installed) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HyperOsPowerKeeperPreset.entries.forEach { preset ->
                OutlinedButton(
                    onClick = { vm.applyPowerKeeperPreset(preset) },
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(preset.label, fontWeight = FontWeight.Medium)
                        Text(preset.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            TextButton(
                onClick = { vm.clearPowerKeeperDfps() },
                enabled = enabled,
            ) {
                Text("Clear PowerKeeper dynamic FPS cache")
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    StatusBlock(
        title = "HyperOS Cool-Down",
        statusLine = if (!state.privilege.hasRoot) {
            "Root required to read logcat, misight, and kernel cool-down state."
        } else {
            "Logcat silenced ${cd.logcatSilencedCount}/${cd.logcatTotalCount} · telemetry ${cd.telemetryDisabledCount}/${cd.telemetryInstalledCount} · kernel=${if (cd.isKernelCoolActive) "cool" else "stock"}"
        },
        isError = false,
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { vm.applySafeCoolDown() },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Apply Safe")
        }
        OutlinedButton(
            onClick = { vm.restoreAllCoolDown() },
            enabled = enabled && cd.hasAnyOverrideActive,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Restore Stock")
        }
    }

    ToggleRow(
        title = "Silence noisy HyperOS logcat tags",
        subtitle = "Sets persist/live log tags to S to reduce CPU wakeups.",
        checked = cd.isLogcatSilenced,
        enabled = enabled,
        onCheckedChange = { vm.setLogcatSilenced(it) },
    )
    ToggleRow(
        title = "Freeze telemetry bloat & misight",
        subtitle = "Disables telemetry packages (keeps guardprovider intact) and reapplies on boot.",
        checked = cd.isTelemetryFrozen,
        enabled = enabled,
        onCheckedChange = { vm.setTelemetryFrozen(it) },
    )
    ToggleRow(
        title = "ZRAM/WALT cool-down",
        subtitle = "Applies page-cluster=0 and balanced WALT thresholds with stock backup and boot reapply.",
        checked = cd.isKernelCoolActive,
        enabled = enabled,
        onCheckedChange = { vm.setKernelCoolDown(it) },
    )
    ToggleRow(
        title = "Freeze interconnect & AI services",
        subtitle = "Stops Mi Connect, Mirror, MiLink, and AICR background services.",
        checked = cd.isInterconnectFrozen,
        enabled = enabled && cd.interconnectInstalledCount > 0,
        onCheckedChange = { vm.setInterconnectFrozen(it) },
    )
}

@Composable
private fun DaemonTabContent(state: NagiUiState, vm: NagiViewModel) {
    val d = state.daemon
    val sc = state.securityCenter
    val enabled = state.privilege.hasRoot && !state.busy

    StatusBlock(
        title = "System Daemon (com.miui.daemon)",
        statusLine = when {
            !d.loaded -> "Loading daemon status..."
            !d.installed -> "com.miui.daemon is not installed on this ROM."
            !state.privilege.hasRoot -> "Installed (${d.versionName.ifBlank { "unknown" }}). Root required."
            d.lastError.isNotBlank() -> d.lastError
            else -> "${d.mode.label} · telemetry ${d.telemetryDisabledCount}/${d.telemetryTotalCount} · MQS dump ${formatBytes(d.mqsDumpSizeBytes)}"
        },
        isError = d.lastError.isNotBlank(),
    )

    if (d.installed) {
        ToggleRow(
            title = "Silence daemon telemetry",
            subtitle = "Keeps startup JobServices enabled so HyperOS 3 MiuiPerfService does not crash-loop.",
            checked = d.telemetryDisabledCount >= d.telemetryTotalCount && d.telemetryTotalCount > 0,
            enabled = enabled,
            onCheckedChange = { vm.setDaemonSilenced(it) },
        )
        OutlinedButton(
            onClick = { vm.clearMqsLogs() },
            enabled = enabled,
            modifier = Modifier.heightIn(min = 46.dp),
        ) {
            Text("Clear MQS Dump Logs")
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    StatusBlock(
        title = "Security Center",
        statusLine = when {
            !sc.loaded -> "Loading Security Center status..."
            !sc.installed -> "com.miui.securitycenter is not installed on this ROM."
            !state.privilege.hasRoot -> "Installed (${sc.versionName.ifBlank { "unknown" }}). Root required."
            else -> "Telemetry ${sc.telemetryDisabledCount}/${sc.telemetryTotalCount} · Passport ad=${if (sc.passportAdDisabled) "off" else "on"}"
        },
        isError = false,
    )

    if (sc.installed) {
        ToggleRow(
            title = "Silence Security Center telemetry & ads",
            subtitle = "Disables analytics, push reporters, and passport ad flag.",
            checked = sc.isTelemetrySilenced,
            enabled = enabled,
            onCheckedChange = { vm.setSecurityTelemetrySilenced(it) },
        )
        ToggleRow(
            title = "Disable Game Booster Beauty Service",
            subtitle = "Turns off unused camera beauty hook in game overlay.",
            checked = sc.beautyServiceDisabled,
            enabled = enabled,
            onCheckedChange = { vm.setSecurityBeautyDisabled(it) },
        )
        ToggleRow(
            title = "Enable GPU Tuner switch",
            subtitle = "Sets global GPUTUNER_SWITCH.",
            checked = sc.gpuTunerEnabled,
            enabled = enabled,
            onCheckedChange = { vm.setSecurityGpuTuner(it) },
        )
        ToggleRow(
            title = "Enable Performance Wild Mode QS tile",
            subtitle = "Exposes Security Center's built-in Wild Mode Quick Settings tile.",
            checked = sc.wildModeTileEnabled,
            enabled = enabled,
            onCheckedChange = { vm.setSecurityWildModeTile(it) },
        )
        ToggleRow(
            title = "Enable Vision Enhance default",
            subtitle = "Sets gamebooster_vision_enhance_default_switch.",
            checked = sc.visionEnhanceDefaultEnabled,
            enabled = enabled,
            onCheckedChange = { vm.setSecurityVisionEnhance(it) },
        )
        OutlinedButton(
            onClick = { vm.restoreSecurityCenterStock() },
            enabled = enabled && sc.hasAnyOverrideActive,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp),
        ) {
            Text("Restore Security Center Stock")
        }
    }
}

@Composable
private fun AdsTabContent(state: NagiUiState, vm: NagiViewModel) {
    val msa = state.msa
    val enabled = state.privilege.hasShell && !state.busy

    StatusBlock(
        title = "MSA Ad Blocker",
        statusLine = when {
            !msa.loaded -> "Scanning Xiaomi ad packages..."
            msa.lastError.isNotBlank() -> msa.lastError
            else -> "Disabled ${msa.disabledAdPackagesCount}/${msa.installedAdPackagesCount} ad packages · Private DNS=${msa.privateDnsMode.ifBlank { "default" }}"
        },
        isError = msa.lastError.isNotBlank(),
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { vm.blockAllAds() },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Block All Ads")
        }
        OutlinedButton(
            onClick = { vm.restoreAllAds() },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Restore Stock")
        }
    }

    val adGuardOn = msa.privateDnsMode == "hostname" && msa.privateDnsHost.contains("adguard", ignoreCase = true)
    ToggleRow(
        title = "AdGuard Private DNS",
        subtitle = "Sets dns.adguard-dns.com without editing read-only /system/etc/hosts.",
        checked = adGuardOn,
        enabled = enabled,
        onCheckedChange = { vm.setAdGuardDns(it) },
    )

    if (msa.packages.any { it.installed }) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Managed packages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        msa.packages.filter { it.installed }.forEach { pkg ->
            ToggleRow(
                title = pkg.label,
                subtitle = "${pkg.packageName} · ${pkg.description}",
                checked = !pkg.enabled,
                enabled = enabled,
                onCheckedChange = { wantDisabled -> vm.setAdPackageEnabled(pkg.packageName, enable = !wantDisabled) },
            )
        }
    }
}

@Composable
private fun StatusBlock(title: String, statusLine: String, isError: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            text = statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

private fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MiB", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(Locale.US, "%.0f KiB", safe / 1024.0)
        else -> "$safe B"
    }
}
