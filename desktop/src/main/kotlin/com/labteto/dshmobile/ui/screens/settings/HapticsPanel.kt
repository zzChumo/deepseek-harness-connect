package com.labteto.dshmobile.ui.screens.settings

import androidx.compose.runtime.Composable
import com.labteto.dshmobile.ui.theme.HapticStrength

/**
 * Desktop counterpart of the Appearance screen's haptics panel.
 *
 * A Windows PC has no vibration motor, so there is no strength to pick and no "try it" buttons to
 * press. The Appearance screen keeps the on/off switch the phone app has; this panel renders
 * nothing rather than promising feedback that cannot happen. (Open question for the owner: hide
 * the switch too, or keep it for settings-file compatibility with the phone.)
 */
@Composable
internal fun HapticsPanel(
    strength: HapticStrength,
    onStrength: (HapticStrength) -> Unit,
) = Unit
