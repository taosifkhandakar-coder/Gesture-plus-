package com.vijayyaso.navgesture.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.diagnostics.ServiceStatus
import com.vijayyaso.navgesture.setup.SetupFlag
import com.vijayyaso.navgesture.setup.TileAddOutcome
import com.vijayyaso.navgesture.shizuku.ShizukuManager
import com.vijayyaso.navgesture.shizuku.ShizukuStatus
import com.vijayyaso.navgesture.ui.theme.IconTint

@Composable
internal fun PermissionWizardScreen(
    model: AppModel,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val shizukuStatus by ShizukuManager.status.collectAsState()
    val shizukuInstalled = remember(context, shizukuStatus) { ShizukuManager.isInstalled(context) }
    var tileOutcome by rememberSaveable(stateSaver = TileOutcomeSaver) {
        mutableStateOf<TileAddOutcome?>(
            TileAddOutcome.Unsupported.takeUnless { TileAddOutcome.promptAvailable(Build.VERSION.SDK_INT) },
        )
    }

    val accessibilityDone = model.status == ServiceStatus.WORKING
    val usageDone = model.usageAccess
    val shizukuDone = shizukuStatus == ShizukuStatus.READY
    val batteryDone = model.batteryUnrestricted || model.record.batteryConfirmed
    val autostartDone = model.record.autostartConfirmed
    val tileDone = model.record.tileAdded

    val essentialTotal = if (shizukuStatus == ShizukuStatus.NEEDS_PERMISSION || shizukuDone) 3 else 2
    val essentialDone = listOfNotNull(
        accessibilityDone,
        usageDone,
        shizukuDone.takeIf { essentialTotal == 3 },
    ).count { it }
    val allEssentialsDone = accessibilityDone && usageDone && shizukuStatus != ShizukuStatus.NEEDS_PERMISSION

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = GroupIcon(
                    icon = if (allEssentialsDone) Icons.Filled.CheckCircle else Icons.Filled.Lock,
                    tint = if (allEssentialsDone) IconTint.GREEN else IconTint.BLUE,
                ),
                size = 44.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.wizard_heading),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.wizard_progress, essentialDone, essentialTotal),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SupportingText(stringResource(R.string.wizard_subheading))
        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { essentialDone.toFloat() / essentialTotal.coerceAtLeast(1) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50)),
        )
    }

    SettingsGroup(title = stringResource(R.string.wizard_section_essential)) {
        if (model.restrictedSettingsApply) {
            val done = model.record.restrictedSettingsConfirmed || model.record.serviceEverEnabled ||
                model.status != ServiceStatus.OFF
            InfoRow(
                title = stringResource(R.string.step_restricted),
                supporting = stringResource(
                    if (done) R.string.step_confirmed else R.string.step_restricted_body,
                ),
                trailing = {
                    StatusChip(
                        label = stringResource(if (done) R.string.chip_done else R.string.chip_check),
                        tone = if (done) Tone.GOOD else Tone.ATTENTION,
                    )
                },
                actions = if (done) null else {
                    {
                        FilledTonalButton(onClick = { openAppInfo(context) }) {
                            Text(stringResource(R.string.action_open_app_info))
                        }
                        TextButton(onClick = { model.setFlag(SetupFlag.RESTRICTED_SETTINGS_CONFIRMED, true) }) {
                            Text(stringResource(R.string.action_i_did_it))
                        }
                    }
                },
            )
        }

        InfoRow(
            title = stringResource(R.string.step_accessibility),
            supporting = stringResource(
                when (model.status) {
                    ServiceStatus.WORKING -> R.string.step_accessibility_done
                    ServiceStatus.STOPPED -> R.string.step_accessibility_stopped
                    ServiceStatus.OFF -> R.string.step_accessibility_body
                },
            ),
            trailing = {
                StatusChip(
                    label = stringResource(if (accessibilityDone) R.string.chip_done else R.string.chip_to_do),
                    tone = if (accessibilityDone) Tone.GOOD else Tone.ATTENTION,
                )
            },
            actions = if (accessibilityDone) null else {
                {
                    FilledTonalButton(onClick = { model.requestAccessibility(context) }) {
                        Text(
                            stringResource(
                                if (model.status == ServiceStatus.STOPPED) {
                                    R.string.action_fix
                                } else {
                                    R.string.action_turn_on
                                },
                            ),
                        )
                    }
                }
            },
        )

        InfoRow(
            title = stringResource(R.string.label_usage_access),
            supporting = stringResource(
                if (usageDone) R.string.wizard_usage_done else R.string.wizard_usage_body,
            ),
            trailing = {
                StatusChip(
                    label = stringResource(if (usageDone) R.string.chip_done else R.string.chip_to_do),
                    tone = if (usageDone) Tone.GOOD else Tone.ATTENTION,
                )
            },
            actions = if (usageDone) null else {
                {
                    FilledTonalButton(onClick = { openUsageAccess(context) }) {
                        Text(stringResource(R.string.action_grant_usage_access))
                    }
                }
            },
        )

        InfoRow(
            title = stringResource(R.string.wizard_shizuku_title),
            supporting = stringResource(
                when {
                    shizukuDone -> R.string.wizard_shizuku_ready
                    shizukuStatus == ShizukuStatus.NEEDS_PERMISSION -> R.string.wizard_shizuku_needs_permission
                    shizukuInstalled -> R.string.wizard_shizuku_not_running
                    else -> R.string.wizard_shizuku_not_installed
                },
            ),
            trailing = {
                StatusChip(
                    label = stringResource(
                        when {
                            shizukuDone -> R.string.chip_done
                            shizukuStatus == ShizukuStatus.NEEDS_PERMISSION -> R.string.chip_to_do
                            else -> R.string.chip_optional
                        },
                    ),
                    tone = when {
                        shizukuDone -> Tone.GOOD
                        shizukuStatus == ShizukuStatus.NEEDS_PERMISSION -> Tone.ATTENTION
                        else -> Tone.NEUTRAL
                    },
                )
            },
            actions = when {
                shizukuDone -> null
                shizukuStatus == ShizukuStatus.NEEDS_PERMISSION -> {
                    {
                        FilledTonalButton(onClick = { ShizukuManager.requestPermission() }) {
                            Text(stringResource(R.string.action_allow))
                        }
                    }
                }
                shizukuInstalled -> {
                    {
                        FilledTonalButton(onClick = { openShizuku(context) }) {
                            Text(stringResource(R.string.wizard_open_shizuku))
                        }
                    }
                }
                else -> null
            },
        )
    }

    SettingsGroup(
        title = stringResource(R.string.wizard_section_optional),
        footer = stringResource(
            if (model.diagnostics.navigationIntegrationAvailable) {
                R.string.setup_footer_hyperos
            } else {
                R.string.setup_footer
            },
        ),
    ) {
        InfoRow(
            title = stringResource(R.string.step_battery),
            supporting = stringResource(
                if (batteryDone) R.string.step_confirmed else R.string.step_battery_body,
            ),
            trailing = {
                StatusChip(
                    label = stringResource(if (batteryDone) R.string.chip_done else R.string.chip_check),
                    tone = if (batteryDone) Tone.GOOD else Tone.NEUTRAL,
                )
            },
            actions = if (batteryDone) null else {
                {
                    FilledTonalButton(onClick = { openAppInfo(context) }) {
                        Text(stringResource(R.string.action_open_app_info))
                    }
                    TextButton(onClick = { model.setFlag(SetupFlag.BATTERY_CONFIRMED, true) }) {
                        Text(stringResource(R.string.action_i_did_it))
                    }
                }
            },
        )

        if (model.diagnostics.navigationIntegrationAvailable) {
            InfoRow(
                title = stringResource(R.string.step_autostart),
                supporting = stringResource(
                    if (autostartDone) R.string.step_confirmed else R.string.step_autostart_body,
                ),
                trailing = {
                    StatusChip(
                        label = stringResource(if (autostartDone) R.string.chip_done else R.string.chip_check),
                        tone = if (autostartDone) Tone.GOOD else Tone.NEUTRAL,
                    )
                },
                actions = if (autostartDone) null else {
                    {
                        FilledTonalButton(onClick = { openAutostart(context) }) {
                            Text(stringResource(R.string.action_open_autostart))
                        }
                        TextButton(onClick = { model.setFlag(SetupFlag.AUTOSTART_CONFIRMED, true) }) {
                            Text(stringResource(R.string.action_i_did_it))
                        }
                    }
                },
            )
        }

        if (TileAddOutcome.promptAvailable(Build.VERSION.SDK_INT)) {
            InfoRow(
                title = stringResource(R.string.step_tile),
                supporting = listOfNotNull(
                    stringResource(if (tileDone) R.string.step_tile_done else R.string.step_tile_body),
                    tileOutcome?.let { wizardTileMessage(it) },
                ).joinToString("\n"),
                trailing = {
                    StatusChip(
                        label = stringResource(if (tileDone) R.string.chip_done else R.string.chip_optional),
                        tone = if (tileDone) Tone.GOOD else Tone.NEUTRAL,
                    )
                },
                actions = if (tileDone) null else {
                    {
                        FilledTonalButton(onClick = { requestTile(context) { tileOutcome = it } }) {
                            Text(stringResource(R.string.action_add_tile))
                        }
                    }
                },
            )
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    ) {
        Button(
            onClick = {
                model.setFlag(SetupFlag.WIZARD_SEEN, true)
                onFinish()
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(TestTags.WIZARD_CONTINUE),
        ) {
            Text(
                stringResource(
                    if (allEssentialsDone) R.string.action_done else R.string.wizard_continue,
                ),
            )
        }
        if (!allEssentialsDone) {
            OutlinedButton(
                onClick = {
                    model.setFlag(SetupFlag.WIZARD_SEEN, true)
                    onFinish()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(TestTags.WIZARD_SKIP),
            ) {
                Text(stringResource(R.string.wizard_skip))
            }
        }
    }
}

@Composable
private fun wizardTileMessage(outcome: TileAddOutcome): String = when (outcome) {
    TileAddOutcome.Added -> stringResource(R.string.tile_add_added)
    TileAddOutcome.AlreadyAdded -> stringResource(R.string.tile_add_already)
    TileAddOutcome.Dismissed -> stringResource(R.string.tile_add_dismissed)
    is TileAddOutcome.Refused -> stringResource(R.string.tile_add_refused, outcome.code)
    is TileAddOutcome.Failed -> stringResource(R.string.tile_add_failed, outcome.reason)
    TileAddOutcome.Unsupported -> stringResource(R.string.tile_add_unsupported)
}
