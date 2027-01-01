package fi.voima.thor.panel.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.dataRate
import fi.voima.thor.ui.duration
import fi.voima.thor.ui.percent

/** Immutable snapshot rendered by [PanelStatusBar]. */
data class PanelStatusBarState(
    val clockText: String = "12:00",
    val isRecording: Boolean = false,
    val recordingElapsedText: String = "00:00",
    val bluetoothConnected: Boolean = false,
    val networkConnected: Boolean = false,
    val networkRxBytesPerSec: Double = 0.0,
    val wifiConnected: Boolean = false,
    val wifiLevel: Int = 3,
    val batteryPercent: Int = 100,
    val batteryCharging: Boolean = false,
    /** The charger runs the Thor and leaves the battery alone (Direct Power Supply). */
    val directPower: Boolean = false,
    val batteryMinutes: Int? = null,
)

/**
 * Top status bar of the Thor bottom-screen panel.
 *
 * Left cluster: clock (not a control) and, while recording, the pill that stops the recording.
 * Right cluster: Bluetooth icon, `<0.5 KB/s`-suppressed network speed, 4-level Wi-Fi icon,
 * and custom Canvas battery (`25 × 14` raw dp) + percentage.
 */
@Composable
fun PanelStatusBar(
    state: PanelStatusBarState,
    onRecordingBadgeClick: () -> Unit,
    isEditingLayout: Boolean = false,
    recordingStopInteractive: Boolean = !isEditingLayout,
    islandVisible: Boolean = false,
    islandExpanded: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current

    val remaining = state.batteryMinutes?.takeUnless { state.batteryCharging || state.directPower || islandExpanded }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp).padding(start = 15.tdp, end = 15.tdp, bottom = 8.dp),
    ) {
        // Left cluster: clock + optional recording badge
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.tdp),
        ) {
            Text(
                text = state.clockText,
                color = palette.primary,
                fontSize = 15.tsp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.tdp),
            )

            if (state.isRecording && !islandExpanded) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.tdp))
                        .background(palette.recordingBadgeFill)
                        .then(
                            if (recordingStopInteractive) {
                                Modifier
                                    .panelClick(onClick = onRecordingBadgeClick)
                                    .semantics { contentDescription = str(R.string.stop_recording_x, state.recordingElapsedText) }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 8.tdp, vertical = 3.tdp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.tdp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.tdp)
                            .clip(RoundedCornerShape(1.5f.tdp))
                            .background(palette.recordingBadgeContent),
                    )
                    Text(
                        text = state.recordingElapsedText,
                        color = palette.recordingBadgeContent,
                        fontSize = 12.tsp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Center: tiny Editing pill while dual-screen tile edit mode is active
        if (isEditingLayout) {
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(10.tdp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .border(1.dp, palette.accent.copy(alpha = 0.40f), RoundedCornerShape(10.tdp))
                    .padding(horizontal = 10.tdp, vertical = 2.tdp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.tdp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.tdp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
                Text(
                    text = str(R.string.editing),
                    color = palette.accentInk,
                    fontSize = 11.tsp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        // Leave the middle of the bar free for the island or edit badge.
        val compact = islandVisible || isEditingLayout
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.tdp),
        ) {
            if (state.bluetoothConnected && !islandExpanded) {
                PanelIconImage(
                    icon = PanelIcons.bluetoothStatus,
                    contentDescription = str(R.string.bluetooth_connected),
                    tint = palette.primary,
                    modifier = Modifier.size(16.tdp),
                )
            }

            if (state.networkConnected && !islandExpanded && !(compact && remaining != null)) {
                Text(
                    text = dataRate(state.networkRxBytesPerSec),
                    color = palette.primary,
                    fontSize = 15.tsp,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (state.wifiConnected) {
                val blendMode = if (palette.isDark) BlendMode.Modulate else BlendMode.SrcIn
                PanelIconImage(
                    icon = PanelIcons.forWifiLevel(state.wifiLevel),
                    contentDescription = str(R.string.wi_fi_signal),
                    colorFilter = ColorFilter.tint(palette.primary, blendMode),
                    modifier = Modifier.size(17.tdp),
                )
            }

            // The estimate hangs below the battery without moving it off the status bar's line or away from the edge.
            Box(contentAlignment = Alignment.CenterEnd) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.directPower) {
                        Icon(
                            Icons.Rounded.Power,
                            contentDescription = str(R.string.battery_x_direct_power, state.batteryPercent.coerceIn(0, 100)),
                            tint = palette.primary,
                            modifier = Modifier.size(20.tdp),
                        )
                    } else {
                        PanelBatteryCanvas(
                            levelPercent = state.batteryPercent,
                            charging = state.batteryCharging,
                        )
                    }
                    Spacer(modifier = Modifier.width(4.tdp))
                    Text(
                        text = percent(state.batteryPercent.coerceIn(0, 100)),
                        color = palette.primary,
                        fontSize = 15.tsp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (remaining != null) {
                    Text(
                        text = str(R.string.x_left, duration(remaining * 60_000L)),
                        color = palette.smallLabel,
                        fontSize = 10.tsp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(y = 15.tdp).wrapContentWidth(Alignment.End, unbounded = true),
                    )
                }
            }
        }
    }
}

/**
 * Custom Canvas battery indicator (`25 × 14` raw dp):
 * - Left nub: `7%` width × `45%` height, `2 px` corner radius, `primary`
 * - Body outline: stroke `10%` of height, `86%` height, `2 px` corner radius, `primary`
 * - Right-anchored fill bar inset by `1.4 × strokeWidth`: `secondary` above 50%,
 *   linearly interpolated `secondary -> error` from 50% down to 0%
 * - Charging lightning bolt: `70%` body width × `65%` body height in `lightning` colour
 */
@Composable
private fun PanelBatteryCanvas(
    levelPercent: Int,
    charging: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val level = levelPercent.coerceIn(0, 100)
    val fillColor = if (level > 50) {
        palette.secondary
    } else {
        val t = (50 - level) / 50f
        lerp(palette.secondary, palette.error, t)
    }

    val boltPath = remember { Path() }
    val label = if (charging) str(R.string.battery_x_charging, level) else str(R.string.battery_x, level)
    Canvas(
        modifier = modifier
            .size(width = 25.tdp, height = 14.tdp)
            .semantics { contentDescription = label },
    ) {
        val w = size.width
        val h = size.height
        val nubWidth = w * 0.07f
        val nubHeight = h * 0.45f
        val nubTop = (h - nubHeight) / 2f
        val radius = CornerRadius(2f, 2f)

        // Left terminal nub
        drawRoundRect(
            color = palette.primary,
            topLeft = Offset(0f, nubTop),
            size = Size(nubWidth, nubHeight),
            cornerRadius = radius,
        )

        // Body outline
        val strokeWidth = h * 0.10f
        val bodyHeight = h * 0.86f
        val bodyTop = (h - bodyHeight) / 2f
        val bodyLeft = nubWidth + strokeWidth * 0.6f
        val bodyWidth = (w - bodyLeft - strokeWidth / 2f).coerceAtLeast(1f)

        drawRoundRect(
            color = palette.primary,
            topLeft = Offset(bodyLeft, bodyTop),
            size = Size(bodyWidth, bodyHeight),
            cornerRadius = radius,
            style = Stroke(width = strokeWidth),
        )

        // Right-anchored fill bar
        val inset = strokeWidth * 1.4f
        val innerWidth = (bodyWidth - inset * 2f).coerceAtLeast(0f)
        val innerHeight = (bodyHeight - inset * 2f).coerceAtLeast(0f)
        val fillWidth = innerWidth * (level / 100f)
        if (fillWidth > 0f && innerHeight > 0f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(bodyLeft + inset + (innerWidth - fillWidth), bodyTop + inset),
                size = Size(fillWidth, innerHeight),
                cornerRadius = CornerRadius(1f, 1f),
            )
        }

        // Centered charging lightning bolt
        if (charging) {
            val boltW = bodyWidth * 0.70f
            val boltH = bodyHeight * 0.65f
            val cx = bodyLeft + bodyWidth / 2f
            val cy = bodyTop + bodyHeight / 2f
            val left = cx - boltW / 2f
            val top = cy - boltH / 2f

            boltPath.reset()
            boltPath.moveTo(left + boltW * 0.58f, top)
            boltPath.lineTo(left + boltW * 0.18f, top + boltH * 0.56f)
            boltPath.lineTo(left + boltW * 0.48f, top + boltH * 0.56f)
            boltPath.lineTo(left + boltW * 0.40f, top + boltH)
            boltPath.lineTo(left + boltW * 0.82f, top + boltH * 0.44f)
            boltPath.lineTo(left + boltW * 0.52f, top + boltH * 0.44f)
            boltPath.close()
            drawPath(path = boltPath, color = palette.lightning)
        }
    }
}
