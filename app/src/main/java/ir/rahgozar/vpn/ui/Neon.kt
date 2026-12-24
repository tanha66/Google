package ir.rahgozar.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.Canvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Surface with the soft inner glow used by every card on the servers tab. */
@Composable
fun NeonCard(
    modifier: Modifier = Modifier,
    accent: Color = Neon,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(CardSurfaceAlt, CardSurface)))
            .border(1.dp, accent.copy(alpha = 0.14f), RoundedCornerShape(22.dp)),
    ) {
        content()
    }
}

/** Round icon button with a neon rim, as in the design. */
@Composable
fun CircleIconButton(
    enabled: Boolean = true,
    accent: Color = Neon,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(CardSurfaceAlt, DeepBackground)))
            .border(1.dp, accent.copy(alpha = if (enabled) 0.45f else 0.15f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** The four ascending bars that stand in for "signal" in the design. */
@Composable
fun BarsIcon(color: Color = Neon) {
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(5, 8, 11, 14).forEach { height ->
            Box(
                Modifier
                    .width(3.dp)
                    .height(height.dp)
                    .background(color, RoundedCornerShape(2.dp)),
            )
        }
    }
}

/** Green or red pill: healthy, dead, or a measurement. */
@Composable
fun StatusChip(text: String, ok: Boolean) {
    val accent = if (ok) Neon else Danger
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = if (ok) Icons.Filled.Check else Icons.Filled.Close,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(12.dp),
        )
    }
}

/**
 * The shield from the design: outlined, glowing, with a lock inside. Drawn with
 * the canvas so it needs no asset and scales on every density.
 */
@Composable
fun ShieldHero(modifier: Modifier = Modifier, active: Boolean = false) {
    val rim = if (active) Neon else Color(0xFF3BE8C0)
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Violet.copy(alpha = 0.22f),
                            Neon.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        Canvas(modifier = Modifier.size(132.dp)) {
            val w = size.width
            val h = size.height
            val shield = Path().apply {
                moveTo(w * 0.5f, h * 0.03f)
                lineTo(w * 0.95f, h * 0.20f)
                lineTo(w * 0.95f, h * 0.54f)
                cubicTo(w * 0.95f, h * 0.78f, w * 0.74f, h * 0.93f, w * 0.5f, h * 0.99f)
                cubicTo(w * 0.26f, h * 0.93f, w * 0.05f, h * 0.78f, w * 0.05f, h * 0.54f)
                lineTo(w * 0.05f, h * 0.20f)
                close()
            }
            drawPath(shield, color = rim.copy(alpha = 0.16f))
            drawPath(
                shield,
                brush = Brush.linearGradient(listOf(rim, Violet)),
                style = Stroke(width = 5f),
            )
            // body of the lock
            drawRoundRect(
                color = Color(0xFF9FF7E4),
                topLeft = Offset(w * 0.36f, h * 0.44f),
                size = Size(w * 0.28f, h * 0.22f),
                cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
            )
            // shackle
            drawArc(
                color = Color(0xFF9FF7E4),
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w * 0.41f, h * 0.30f),
                size = Size(w * 0.18f, h * 0.24f),
                style = Stroke(width = 8f),
            )
        }
    }
}

/** Red card that says why the last sweep found nothing. */
@Composable
fun ReasonBanner(reasons: Map<String, Int>) {
    val detail = reasons.entries
        .sortedByDescending { it.value }
        .take(3)
        .joinToString(" · ") { "${it.key}×${it.value}" }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(Danger.copy(alpha = 0.22f), CardSurface)))
            .border(1.dp, Danger.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = Danger,
                modifier = Modifier.size(26.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = androidx.compose.ui.res.stringResource(ir.rahgozar.vpn.R.string.servers_failures),
                    style = MaterialTheme.typography.labelMedium,
                    color = Danger,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
