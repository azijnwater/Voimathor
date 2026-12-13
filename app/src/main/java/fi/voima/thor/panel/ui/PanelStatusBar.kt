package fi.voima.thor.panel.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale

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
)

/**
 * Formats network RX speed for the Thor status bar:
 * - Suppresses idle trickle `< 0.5 KB/s` (`< 512 B/s`) to `"0.0KB/S"`.
 * - `< 1000 KB/s` -> `"%.1fKB/S"`.
 * - `>= 1000 KB/s` -> `"%.1fMB/S"`.
 */
fun formatStatusNetworkSpeed(bytesPerSec: Double): String {
    if (!bytesPerSec.isFinite() || bytesPerSec <= 0.0) return "0.0KB/S"
    val kbPerSec = bytesPerSec / 1024.0
    if (kbPerSec < 0.5) return "0.0KB/S"
    return if (kbPerSec < 1000.0) {
        String.format(Locale.US, "%.1fKB/S", kbPerSec)
    } else {
        String.format(Locale.US, "%.1fMB/S", kbPerSec / 1024.0)
    }
}

/**
 * Top status bar of the Thor bottom-screen panel (§3.2).
 *
 * Left cluster: clock (tapping triggers Clean Memory) + active recording badge pill.
 * Right cluster: Bluetooth icon, `<0.5 KB/s`-suppressed network speed, 4-level Wi-Fi icon,
 * and custom Canvas battery (`25 × 14` raw dp) + percentage.
 */
@Composable
fun PanelStatusBar(
    state: PanelStatusBarState,
    onClockClick: () -> Unit,
    onRecordingBadgeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val clockInteraction = remember { MutableInteractionSource() }
    val recInteraction = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 15.tdp, end = 15.tdp, top = 15.tdp, bottom = 0.tdp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // Left cluster: clock + optional recording badge
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.tdp),
        ) {
            Text(
                text = state.clockText,
                color = palette.primary,
                fontSize = 15.tsp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable(
                        interactionSource = clockInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onClockClick,
                    )
                    .padding(horizontal = 6.tdp),
            )

            if (state.isRecording) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.tdp))
                        .background(palette.recordingBadgeFill)
                        .clickable(
                            interactionSource = recInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onRecordingBadgeClick,
                        )
                        .padding(horizontal = 8.tdp, vertical = 3.tdp)
                        .semantics { contentDescription = "Stop recording ${state.recordingElapsedText}" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.tdp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.tdp)
                            .clip(CircleShape)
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

        // Right cluster: Bluetooth, network speed, Wi-Fi, battery
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.tdp),
        ) {
            if (state.bluetoothConnected) {
                PanelIconImage(
                    icon = PanelIcons.bluetoothStatus,
                    contentDescription = "Bluetooth connected",
                    tint = palette.primary,
                    modifier = Modifier.size(16.tdp),
                )
            }

            if (state.networkConnected) {
                Text(
                    text = formatStatusNetworkSpeed(state.networkRxBytesPerSec),
                    color = palette.primary,
                    fontSize = 15.tsp,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (state.wifiConnected) {
                val blendMode = if (palette.isDark) BlendMode.Modulate else BlendMode.SrcIn
                PanelIconImage(
                    icon = PanelIcons.forWifiLevel(state.wifiLevel),
                    contentDescription = "Wi-Fi signal",
                    colorFilter = ColorFilter.tint(palette.primary, blendMode),
                    modifier = Modifier.size(17.tdp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PanelBatteryCanvas(
                    levelPercent = state.batteryPercent,
                    charging = state.batteryCharging,
                )
                Spacer(modifier = Modifier.width(4.tdp))
                Text(
                    text = "${state.batteryPercent.coerceIn(0, 100)}%",
                    color = palette.primary,
                    fontSize = 15.tsp,
                    fontWeight = FontWeight.Bold,
                )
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

    Canvas(
        modifier = modifier
            .size(width = 25.tdp, height = 14.tdp)
            .semantics {
                contentDescription = if (charging) "Battery $level% charging" else "Battery $level%"
            },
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

            val boltPath = Path().apply {
                moveTo(left + boltW * 0.58f, top)
                lineTo(left + boltW * 0.18f, top + boltH * 0.56f)
                lineTo(left + boltW * 0.48f, top + boltH * 0.56f)
                lineTo(left + boltW * 0.40f, top + boltH)
                lineTo(left + boltW * 0.82f, top + boltH * 0.44f)
                lineTo(left + boltW * 0.52f, top + boltH * 0.44f)
                close()
            }
            drawPath(path = boltPath, color = palette.lightning)
        }
    }
}
