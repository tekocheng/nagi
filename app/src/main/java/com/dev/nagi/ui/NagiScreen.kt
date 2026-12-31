package com.dev.nagi.ui

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.nagi.BuildConfig
import com.dev.nagi.data.hyperos.HyperOsPowerKeeperPreset
import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.hyperos.JoyoseOptimizerEngine
import com.dev.nagi.data.hyperos.JoyosePreset
import com.dev.nagi.data.hyperos.ThemePreference
import com.dev.nagi.data.shell.ShizukuStatus
import com.dev.nagi.data.updater.UpdateChannel
import java.util.Locale

@Composable
fun NagiRoot(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    AnimatedContent(
        targetState = state.setupCompleted,
        transitionSpec = {
            (fadeIn(tween(240)) + slideInHorizontally(tween(280)) { if (targetState) it / 8 else -it / 8 })
                .togetherWith(fadeOut(tween(180)))
        },
        label = "setup_or_main",
    ) { setupDone ->
        if (!setupDone) {
            NagiSetupWizard(state = state, vm = vm)
        } else {
            NagiMainScreen(state = state, vm = vm)
        }
    }
}

@Composable
private fun NagiSetupWizard(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .safeDrawingPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NagiMonogram()
                    Column {
                        Text("Nagi", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Setup (${state.wizardStep + 1}/3)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(onClick = { vm.completeSetupWizard() }) {
                    Text("Skip")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(3) { idx ->
                    val active = idx <= state.wizardStep
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp),
                        shape = RoundedCornerShape(2.dp),
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    ) {}
                }
            }

            AnimatedContent(
                targetState = state.wizardStep,
                transitionSpec = {
                    val forward = targetState > initialState
                    (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { if (forward) it / 6 else -it / 6 })
                        .togetherWith(fadeOut(tween(160)) + slideOutHorizontally(tween(220)) { if (forward) -it / 6 else it / 6 })
                },
                modifier = Modifier.weight(1f),
                label = "nagi_wizard_step",
            ) { step ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (step) {
                        0 -> WizardWelcomeStep(
                            state = state,
                            onSetTheme = vm::setThemePreference,
                            onSetDynamicColor = vm::setDynamicColor,
                        )
                        1 -> WizardAccessStep(state = state, vm = vm)
                        else -> WizardSafetyStep(state = state)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.wizardStep > 0) {
                    OutlinedButton(
                        onClick = { vm.setWizardStep(state.wizardStep - 1) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Back", textAlign = TextAlign.Center)
                    }
                }
                Button(
                    onClick = {
                        if (state.wizardStep < 2) {
                            vm.setWizardStep(state.wizardStep + 1)
                        } else {
                            vm.completeSetupWizard()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        if (state.wizardStep < 2) "Continue" else "Open Nagi",
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardWelcomeStep(
    state: NagiUiState,
    onSetTheme: (ThemePreference) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
) {
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Calm HyperOS tuning, scoped and reversible",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Nagi patches Joyose in place, silences PowerKeeper and System Daemon telemetry, and manages Xiaomi ad packages without modifying /system. Internet access is used only for optional GitHub update checks.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Appearance", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemePreference.entries.forEach { pref ->
                    val selected = state.themePref == pref
                    if (selected) {
                        Button(
                            onClick = { onSetTheme(pref) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(pref.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSetTheme(pref) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(pref.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            ToggleRow(
                title = "Material You (Dynamic color)",
                subtitle = if (supportsDynamic) {
                    "Use wallpaper colors on Android 12+. Turn off for Nagi's aizome-slate palette."
                } else {
                    "Requires Android 12+. Using Nagi's aizome-slate palette."
                },
                checked = supportsDynamic && state.dynamicColor,
                enabled = supportsDynamic,
                onCheckedChange = onSetDynamicColor,
            )
        }
    }
}

@Composable
private fun WizardAccessStep(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Check shell access",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Joyose, PowerKeeper, Daemon, Security Center, and Cool-Down require Root. MSA ad blocking works with either Root or Shizuku.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.privilege.hasRoot) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Column {
                    Text(
                        text = if (state.checkingAccess) "Checking Root and Shizuku..." else state.privilege.label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Shizuku: ${state.shizukuStatus.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.shizukuStatus == ShizukuStatus.UNAUTHORIZED) {
                    Button(
                        onClick = { vm.requestShizukuPermission() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Authorize Shizuku")
                    }
                }
                OutlinedButton(
                    onClick = { vm.refreshAll(forceRootProbe = true) },
                    enabled = !state.loading && !state.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Recheck")
                }
            }
        }
    }
}

@Composable
private fun WizardSafetyStep(state: NagiUiState) {
    Spacer(Modifier.height(4.dp))
    Text(
        text = "What Nagi preserves",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SafetyItem(
                title = "System Daemon startup jobs",
                detail = "HyperOS 3 startup JobServices stay enabled so MiuiPerfService does not crash-loop.",
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SafetyItem(
                title = "HyperOS 3 SmartP.db stays writable",
                detail = "Read-only 0444 locking is disabled on SmartP.db because SmartOpService requires write access.",
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SafetyItem(
                title = "Prior Private DNS is saved",
                detail = "Turning off AdGuard or restoring ads puts back the Private DNS setting you had before.",
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SafetyItem(
                title = "Detected components",
                detail = "Joyose: ${if (state.joyose.installed) "present" else "absent"}, PowerKeeper: ${if (state.powerKeeper.installed) "present" else "absent"}, Daemon: ${if (state.daemon.installed) "present" else "absent"}.",
            )
        }
    }
}

@Composable
private fun SafetyItem(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun NagiMainScreen(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    val isDark = when (state.themePref) {
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }
    val scroll = rememberScrollState()
    var logExpanded by remember { mutableStateOf(false) }

    state.pendingConfirm?.let { pending ->
        NagiConfirmDialog(
            action = pending,
            onDismiss = vm::dismissConfirm,
            onConfirm = vm::executePendingConfirm,
        )
    }

    if (state.showUpdateDialog) {
        NagiUpdateDialog(state = state, vm = vm)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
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
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NagiMonogram()
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nagi",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.checkingAccess) "Checking shell access..." else "HyperOS Suite, ${state.privilege.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.setShowUpdateDialog(true) }) {
                        BadgedBox(
                            badge = {
                                if (state.availableUpdate != null) {
                                    Badge()
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = if (state.availableUpdate != null) "App updates, update available" else "App updates",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = vm::openSetupWizard) {
                        Icon(
                            imageVector = Icons.Rounded.SettingsSuggest,
                            contentDescription = "Open setup wizard",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
                    IconButton(onClick = { vm.cycleTheme(isDark) }) {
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

            // Pinned dismissible status banner so bottom-toggle errors stay visible immediately.
            AnimatedVisibility(
                visible = state.banner.isNotBlank(),
                enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (state.isBannerError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.banner,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.isBannerError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 6.dp),
                        )
                        IconButton(onClick = vm::dismissBanner) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss message",
                                tint = if (state.isBannerError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!state.checkingAccess && !state.privilege.hasShell) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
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
                                    Button(
                                        onClick = vm::requestShizukuPermission,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("Authorize Shizuku")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { vm.refreshAll(forceRootProbe = true) },
                                    enabled = !state.loading && !state.busy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Recheck")
                                }
                            }
                        }
                    }
                }

                AnimatedContent(
                    targetState = state.activeTab,
                    transitionSpec = {
                        val forward = targetState.ordinal > initialState.ordinal
                        (fadeIn(tween(200)) + slideInHorizontally(tween(240)) { if (forward) it / 10 else -it / 10 })
                            .togetherWith(fadeOut(tween(140)))
                    },
                    label = "nagi_tab_body",
                ) { tab ->
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (tab) {
                            NagiTab.JOYOSE -> JoyoseTabContent(state, vm)
                            NagiTab.POWER -> PowerTabContent(state, vm)
                            NagiTab.DAEMON -> DaemonTabContent(state, vm)
                            NagiTab.ADS -> AdsTabContent(state, vm)
                        }
                    }
                }

                if (state.logLines.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { logExpanded = !logExpanded }
                                .semantics { stateDescription = if (logExpanded) "Expanded" else "Collapsed" }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val logLabel = if (state.logTotalCount > state.logLines.size) {
                                "Action log (last ${state.logLines.size} of ${state.logTotalCount})"
                            } else {
                                "Action log (${state.logLines.size})"
                            }
                            Text(logLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = vm::clearLog) { Text("Clear") }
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
                                SelectionContainer {
                                    Text(
                                        text = state.logLines.joinToString("\n"),
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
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
private fun NagiMonogram() {
    Surface(
        modifier = Modifier.size(34.dp),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "凪",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun NagiConfirmDialog(
    action: NagiConfirmAction,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val (title, body, confirmLabel, destructive) = when (action) {
        NagiConfirmAction.WIPE_JOYOSE_ROW -> Quad(
            "Wipe booster_config?",
            JoyosePreset.WIPE_BOOSTER_ROW.cautionNote,
            "Wipe Row",
            true,
        )
        NagiConfirmAction.RESTORE_JOYOSE_STOCK -> Quad(
            "Restore Joyose stock backup?",
            "Verifies SQLite integrity of your saved stock backup, overwrites the live DB, and unlocks cloud sync.",
            "Restore",
            false,
        )
        NagiConfirmAction.RESTORE_ALL_COOLDOWN -> Quad(
            "Restore all cool-down tweaks?",
            "Re-enables telemetry and interconnect packages, clears noisy logcat overrides, restores ZRAM/WALT values, and disables boot reapply.",
            "Restore",
            false,
        )
        NagiConfirmAction.RESTORE_SECURITY_CENTER -> Quad(
            "Restore Security Center stock?",
            "Re-enables Security Center telemetry components, BeautyService, passport ads flag, and hides the Wild Mode tile. Daemon and Ads settings are kept intact.",
            "Restore",
            false,
        )
        NagiConfirmAction.BLOCK_ALL_ADS -> Quad(
            "Block all Xiaomi ads?",
            "Disables installed ad packages, clears their app data with pm clear, revokes background/wake-lock ops, and sets personalized_ad_enabled=0.",
            "Block Ads",
            true,
        )
        NagiConfirmAction.RESTORE_ALL_ADS -> Quad(
            "Restore Xiaomi ad packages?",
            "Re-enables installed ad packages, resets personalized_ad_enabled=1, and restores your previous Private DNS setting if Nagi changed it.",
            "Restore",
            false,
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body, style = MaterialTheme.typography.bodySmall) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun NagiUpdateDialog(
    state: NagiUiState,
    vm: NagiViewModel,
) {
    val update = state.availableUpdate
    val hasVerifiedApk = state.verifiedUpdateApk != null && !state.downloadingUpdate
    AlertDialog(
        onDismissRequest = { vm.setShowUpdateDialog(false) },
        title = { Text("App Updates") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Installed: v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Release channel", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UpdateChannel.entries.forEach { ch ->
                            val selected = state.updateChannel == ch
                            if (selected) {
                                Button(
                                    onClick = { vm.selectUpdateChannel(ch) },
                                    enabled = !state.downloadingUpdate,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text(ch.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { vm.selectUpdateChannel(ch) },
                                    enabled = !state.downloadingUpdate,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text(ch.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    Text(
                        text = if (state.updateChannel == UpdateChannel.STABLE) {
                            "Offers tagged Stable releases only."
                        } else {
                            "Offers CI pre-releases and newer Stable releases."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ToggleRow(
                    title = "Check automatically on launch",
                    subtitle = "Checks GitHub Releases silently in the background.",
                    checked = state.autoCheckUpdates,
                    enabled = true,
                    onCheckedChange = vm::setAutoCheckUpdates,
                )
                if (state.checkingUpdate) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Checking GitHub Releases...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (state.updateError.isNotBlank()) {
                    Text(
                        text = state.updateError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (update != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = update.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${update.tagName} (${if (update.isPrerelease) "CI pre-release" else "Stable"})",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (update.notes.isNotBlank()) {
                                Text(
                                    text = update.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 120.dp)
                                        .verticalScroll(rememberScrollState()),
                                )
                            }
                            if (state.downloadingUpdate) {
                                if (state.downloadProgress < 0) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text(
                                        text = "Downloading and verifying SHA-256...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        progress = { (state.downloadProgress / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        text = "Downloading and verifying SHA-256 (${state.downloadProgress}%)...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else if (hasVerifiedApk && !state.canInstallPackages) {
                                Text(
                                    text = "Allow Nagi to install unknown apps in Android settings before installing.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (!state.downloadingUpdate) {
                        TextButton(
                            onClick = { vm.checkForUpdates(silent = false) },
                            enabled = !state.checkingUpdate,
                        ) {
                            Text("Check Again")
                        }
                    }
                }
                if (state.updateStatus.isNotBlank() && !state.downloadingUpdate) {
                    Text(
                        text = state.updateStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            when {
                state.downloadingUpdate -> TextButton(onClick = { vm.cancelUpdateDownload() }) {
                    Text("Cancel Download")
                }
                hasVerifiedApk && !state.canInstallPackages -> Button(onClick = vm::openInstallPermissionSettings) {
                    Text("Allow Install")
                }
                hasVerifiedApk -> Button(onClick = vm::installVerifiedUpdate) {
                    Text("Install Update")
                }
                update != null -> Button(onClick = vm::downloadAvailableUpdate) {
                    Text("Download & Verify")
                }
                else -> Button(
                    onClick = { vm.checkForUpdates(silent = false) },
                    enabled = !state.checkingUpdate,
                ) {
                    Text("Check Now")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { vm.setShowUpdateDialog(false) }) {
                Text(if (state.downloadingUpdate) "Hide" else "Close")
            }
        },
    )
}

@Composable
private fun JoyoseTabContent(state: NagiUiState, vm: NagiViewModel) {
    val j = state.joyose
    val rootReady = state.privilege.hasRoot && !state.busy
    val dbReady = rootReady && j.loaded && j.dbExists
    val isSmartP = JoyoseOptimizerEngine.isHyperOs3SmartPStatus(j)

    StatusBlock(
        title = "Joyose Optimizer",
        statusLine = when {
            !j.loaded -> "Loading Joyose status..."
            !j.installed -> "com.xiaomi.joyose is not installed on this ROM."
            !state.privilege.hasRoot -> "Installed (${j.versionName.ifBlank { "unknown" }}). Root required to inspect DB."
            j.lastError.isNotBlank() -> j.lastError
            !j.dbExists -> "Awaiting initial Joyose cloud sync (no SmartP.db or teg_config.db found)."
            else -> "${j.detectedMode.label}, ${j.dbSourceLabel.ifBlank { j.dbPath.substringAfterLast('/') }}, ${j.rows.size} row(s)"
        },
        isError = j.lastError.isNotBlank(),
    )

    if (j.installed) {
        if (j.booster.rowPresent) {
            val fpsText = j.booster.dynamicFps.ifBlank { "unset" }
            Text(
                text = "booster_config v${j.booster.version} | dynamic_fps=$fpsText | tracked games=${j.booster.trackedGamesCount}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("In-place presets", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            JoyosePreset.entries.forEach { preset ->
                PresetCard(
                    title = preset.label,
                    subtitle = preset.tagline,
                    enabled = dbReady,
                    onClick = {
                        if (preset == JoyosePreset.WIPE_BOOSTER_ROW) {
                            vm.requestConfirm(NagiConfirmAction.WIPE_JOYOSE_ROW)
                        } else {
                            vm.applyJoyosePreset(preset)
                        }
                    },
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        ToggleRow(
            title = "Lock cloud auto-sync",
            subtitle = "Disables CloudServerReceiver and JoyoseJobScheduleService so Xiaomi cloud does not overwrite patches.",
            checked = j.isSyncComponentLocked,
            enabled = rootReady && j.loaded,
            onCheckedChange = { vm.setJoyoseSyncLocked(it) },
        )

        ToggleRow(
            title = "Read-only DB lock (0444)",
            subtitle = if (isSmartP) {
                "Disabled on HyperOS 3 SmartP.db because SmartOpService crashes without write access. Use Lock cloud auto-sync instead."
            } else {
                "Checkpoints WAL and locks legacy teg_config.db to 0444."
            },
            checked = !isSmartP && j.dbReadOnlyLocked,
            enabled = dbReady && !isSmartP,
            onCheckedChange = { vm.setJoyoseDbReadOnly(it) },
        )

        Button(
            onClick = { vm.requestConfirm(NagiConfirmAction.RESTORE_JOYOSE_STOCK) },
            enabled = rootReady && j.loaded && j.backupExists,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(
                if (j.backupExists) "Restore Stock Backup & Unlock Sync" else "No Stock Backup Saved Yet",
                textAlign = TextAlign.Center,
            )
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
            else -> "${pk.mode.label}, telemetry ${pk.telemetryDisabledCount}/${pk.telemetryTotalCount}, killers ${pk.killerDisabledCount}/${pk.killerTotalCount}"
        },
        isError = pk.lastError.isNotBlank(),
    )

    if (pk.installed) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HyperOsPowerKeeperPreset.entries.forEach { preset ->
                PresetCard(
                    title = preset.label,
                    subtitle = preset.subtitle,
                    enabled = enabled && pk.loaded,
                    onClick = { vm.applyPowerKeeperPreset(preset) },
                )
            }
            TextButton(
                onClick = vm::clearPowerKeeperDfps,
                enabled = enabled && pk.loaded,
            ) {
                Text("Clear PowerKeeper dynamic FPS cache")
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    StatusBlock(
        title = "HyperOS Cool-Down",
        statusLine = when {
            !cd.loaded -> "Loading cool-down status..."
            !state.privilege.hasRoot -> "Root required to read logcat, misight, and kernel cool-down state."
            cd.lastError.isNotBlank() -> cd.lastError
            else -> "Logcat ${cd.logcatSilencedCount}/${cd.logcatTotalCount}, telemetry ${cd.telemetryDisabledCount}/${cd.telemetryInstalledCount}, kernel=${if (cd.isKernelCoolActive) "cool" else "stock"}"
        },
        isError = cd.lastError.isNotBlank(),
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = vm::applySafeCoolDown,
            enabled = enabled && cd.loaded,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Apply Safe", textAlign = TextAlign.Center)
        }
        OutlinedButton(
            onClick = { vm.requestConfirm(NagiConfirmAction.RESTORE_ALL_COOLDOWN) },
            enabled = enabled && cd.loaded && cd.hasAnyOverrideActive,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Restore Stock", textAlign = TextAlign.Center)
        }
    }

    ToggleRow(
        title = "Silence noisy HyperOS logcat tags",
        subtitle = "Sets persist/live log tags to S to reduce CPU wakeups.",
        checked = cd.isLogcatSilenced,
        enabled = enabled && cd.loaded,
        onCheckedChange = { vm.setLogcatSilenced(it) },
    )
    ToggleRow(
        title = "Freeze telemetry bloat & misight",
        subtitle = if (cd.telemetryInstalledCount == 0 && cd.loaded && state.privilege.hasRoot) {
            "No matching telemetry bloat packages found on this ROM."
        } else {
            "Disables telemetry packages (keeps guardprovider intact) and stops misight."
        },
        checked = cd.isTelemetryFrozen,
        enabled = enabled && cd.loaded && cd.telemetryInstalledCount > 0,
        onCheckedChange = { vm.setTelemetryFrozen(it) },
    )
    ToggleRow(
        title = "Reapply telemetry freeze on boot",
        subtitle = "Runs a WorkManager job after reboot when Root is ready.",
        checked = cd.telemetryBootEnabled,
        enabled = enabled && cd.loaded && (cd.telemetryInstalledCount > 0 || cd.telemetryBootEnabled),
        onCheckedChange = { vm.setTelemetryBootEnabled(it) },
    )
    ToggleRow(
        title = "ZRAM/WALT cool-down",
        subtitle = "Applies page-cluster=0 and balanced WALT thresholds with a stock backup.",
        checked = cd.isKernelCoolActive,
        enabled = enabled && cd.loaded,
        onCheckedChange = { vm.setKernelCoolDown(it) },
    )
    ToggleRow(
        title = "Reapply ZRAM/WALT on boot",
        subtitle = "Independently controls boot reapply for ZRAM/WALT nodes only.",
        checked = cd.kernelBootEnabled,
        enabled = enabled && cd.loaded,
        onCheckedChange = { vm.setKernelBootEnabled(it) },
    )
    ToggleRow(
        title = "Freeze interconnect & AI services",
        subtitle = if (cd.interconnectInstalledCount == 0 && cd.loaded && state.privilege.hasRoot) {
            "No matching interconnect or AI packages found on this ROM."
        } else {
            "Stops Mi Connect, Mirror, MiLink, and AICR background services."
        },
        checked = cd.isInterconnectFrozen,
        enabled = enabled && cd.loaded && cd.interconnectInstalledCount > 0,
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
            else -> "${d.mode.label}, telemetry ${d.telemetryDisabledCount}/${d.telemetryTotalCount}, MQS dump ${formatBytes(d.mqsDumpSizeBytes)}"
        },
        isError = d.lastError.isNotBlank(),
    )

    if (d.installed) {
        ToggleRow(
            title = "Silence daemon telemetry",
            subtitle = "Keeps startup JobServices enabled so HyperOS 3 MiuiPerfService does not crash-loop.",
            checked = d.telemetryDisabledCount >= d.telemetryTotalCount && d.telemetryTotalCount > 0,
            enabled = enabled && d.loaded,
            onCheckedChange = { vm.setDaemonSilenced(it) },
        )
        OutlinedButton(
            onClick = vm::clearMqsLogs,
            enabled = enabled && d.loaded,
            modifier = Modifier.heightIn(min = 48.dp),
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
            sc.lastError.isNotBlank() -> sc.lastError
            else -> "Telemetry ${sc.telemetryDisabledCount}/${sc.telemetryTotalCount}, Passport ad=${if (sc.passportAdDisabled) "off" else "on"}"
        },
        isError = sc.lastError.isNotBlank(),
    )

    if (sc.installed) {
        ToggleRow(
            title = "Silence Security Center telemetry & ads",
            subtitle = "Disables analytics, push reporters, and passport ad flag.",
            checked = sc.isTelemetrySilenced,
            enabled = enabled && sc.loaded,
            onCheckedChange = { vm.setSecurityTelemetrySilenced(it) },
        )
        ToggleRow(
            title = "Disable Game Booster Beauty Service",
            subtitle = "Turns off unused camera beauty hook in game overlay.",
            checked = sc.beautyServiceDisabled,
            enabled = enabled && sc.loaded,
            onCheckedChange = { vm.setSecurityBeautyDisabled(it) },
        )
        ToggleRow(
            title = "Enable GPU Tuner switch",
            subtitle = "Sets global GPUTUNER_SWITCH.",
            checked = sc.gpuTunerEnabled,
            enabled = enabled && sc.loaded,
            onCheckedChange = { vm.setSecurityGpuTuner(it) },
        )
        ToggleRow(
            title = "Enable Performance Wild Mode QS tile",
            subtitle = "Exposes Security Center's built-in Wild Mode Quick Settings tile.",
            checked = sc.wildModeTileEnabled,
            enabled = enabled && sc.loaded,
            onCheckedChange = { vm.setSecurityWildModeTile(it) },
        )
        ToggleRow(
            title = "Enable Vision Enhance default",
            subtitle = "Sets gamebooster_vision_enhance_default_switch.",
            checked = sc.visionEnhanceDefaultEnabled,
            enabled = enabled && sc.loaded,
            onCheckedChange = { vm.setSecurityVisionEnhance(it) },
        )
        OutlinedButton(
            onClick = { vm.requestConfirm(NagiConfirmAction.RESTORE_SECURITY_CENTER) },
            enabled = enabled && sc.loaded && sc.hasAnyOverrideActive,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Restore Security Center Stock", textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun AdsTabContent(state: NagiUiState, vm: NagiViewModel) {
    val msa = state.msa
    val enabled = state.privilege.hasShell && !state.busy && msa.loaded
    val dnsSummary = when {
        msa.privateDnsMode.equals("hostname", ignoreCase = true) && msa.privateDnsHost.isNotBlank() ->
            msa.privateDnsHost
        msa.privateDnsMode.isNotBlank() -> msa.privateDnsMode
        else -> "default"
    }

    StatusBlock(
        title = "MSA Ad Blocker",
        statusLine = when {
            !msa.loaded -> "Scanning Xiaomi ad packages..."
            msa.lastError.isNotBlank() -> msa.lastError
            else -> "Disabled ${msa.disabledAdPackagesCount}/${msa.installedAdPackagesCount} ad packages, Private DNS=$dnsSummary"
        },
        isError = msa.lastError.isNotBlank(),
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = { vm.requestConfirm(NagiConfirmAction.BLOCK_ALL_ADS) },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Block All Ads", textAlign = TextAlign.Center)
        }
        OutlinedButton(
            onClick = { vm.requestConfirm(NagiConfirmAction.RESTORE_ALL_ADS) },
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text("Restore Stock", textAlign = TextAlign.Center)
        }
    }

    val adGuardOn = NagiViewModel.isAdGuardActive(msa.privateDnsMode, msa.privateDnsHost)
    ToggleRow(
        title = "AdGuard Private DNS",
        subtitle = "Sets ${HyperOsSuiteEngine.ADGUARD_DNS_HOST} and restores your previous Private DNS when disabled.",
        checked = adGuardOn,
        enabled = enabled,
        onCheckedChange = { vm.setAdGuardDns(it) },
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Managed packages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

    val installedPkgs = msa.packages.filter { it.installed }
    if (msa.loaded && installedPkgs.isEmpty()) {
        Text(
            text = "No managed Xiaomi ad packages (msa.global, systemAdSolution, analytics) were detected on this ROM.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        installedPkgs.forEach { pkg ->
            ToggleRow(
                title = pkg.label,
                subtitle = "${pkg.packageName}, ${pkg.description}",
                checked = !pkg.enabled,
                enabled = enabled,
                onCheckedChange = { wantDisabled -> vm.setAdPackageEnabled(pkg.packageName, enable = !wantDisabled) },
            )
        }
    }
}

@Composable
private fun PresetCard(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val subColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    OutlinedCard(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subColor)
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
    val titleColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val subColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = titleColor)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subColor)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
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
