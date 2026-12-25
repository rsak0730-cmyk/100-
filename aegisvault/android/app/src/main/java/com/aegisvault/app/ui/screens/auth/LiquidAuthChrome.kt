package com.aegisvault.app.ui.screens.auth

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Deep navy, near-AMOLED background for the sign-in experience. */
val LiquidDeepNavy = Color(0xFF04070F)
private val CyanGlow = Color(0xFF22D3EE)
private val BlueGlow = Color(0xFF3B82F6)
private val VioletGlow = Color(0xFF8B5CF6)

/**
 * OS animator scale (1 = normal, 0 = animations off). The user's
 * reduced-motion setting must freeze the liquid drift.
 */
fun animatorDurationScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

/**
 * Animated blue/cyan/violet liquid gradient backdrop.
 *
 * Three soft radial glows drift on slow sine paths. Rendering is a handful
 * of large gradient circles per frame with no allocations in the draw loop,
 * sized for entry-level GPUs (Galaxy A14 class). When the system animator
 * scale is 0 the phase is frozen and no transition is even created.
 */
@Composable
fun LiquidBackground(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) { animatorDurationScale(context) == 0f }
    val phase = if (reducedMotion) {
        0.8f
    } else {
        val transition = rememberInfiniteTransition(label = "liquid")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 18_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "liquid-phase",
        )
        animated
    }

    Box(modifier = modifier.background(LiquidDeepNavy)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            fun blob(cx: Float, cy: Float, radius: Float, color: Color, alpha: Float) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = alpha), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = radius,
                    ),
                    radius = radius,
                    center = Offset(cx, cy),
                )
            }
            blob(
                w * 0.22f + sin(phase) * w * 0.07f,
                h * 0.20f + cos(phase * 0.9f) * h * 0.05f,
                w * 0.72f, CyanGlow, 0.50f,
            )
            blob(
                w * 0.88f + cos(phase * 1.1f) * w * 0.06f,
                h * 0.34f + sin(phase * 0.8f) * h * 0.06f,
                w * 0.62f, BlueGlow, 0.45f,
            )
            blob(
                w * 0.62f + sin(phase * 0.7f + 2f) * w * 0.08f,
                h * 0.92f + cos(phase) * h * 0.05f,
                w * 0.80f, VioletGlow, 0.42f,
            )
            // Fine top sheen for depth.
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = 0.05f), Color.Transparent),
                    endY = h * 0.35f,
                ),
                size = Size(w, h * 0.35f),
            )
        }
        content()
    }
}

/**
 * Cloud-and-lock mark: a cyan→violet gradient cloud with a deep-navy padlock
 * seated in it. Drawn with primitives to keep the auth screens asset-free.
 */
@Composable
fun CloudLockLogo(size: Dp = 96.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cloudBrush = Brush.verticalGradient(
            colors = listOf(Color(0xFF67E8F9), Color(0xFF818CF8), Color(0xFFC084FC)),
            startY = 0f,
            endY = h,
        )
        // Cloud silhouette from overlapping circles + a flat base.
        drawCircle(cloudBrush, radius = w * 0.20f, center = Offset(w * 0.30f, h * 0.62f))
        drawCircle(cloudBrush, radius = w * 0.27f, center = Offset(w * 0.52f, h * 0.50f))
        drawCircle(cloudBrush, radius = w * 0.18f, center = Offset(w * 0.73f, h * 0.63f))
        drawRoundRect(
            brush = cloudBrush,
            topLeft = Offset(w * 0.14f, h * 0.56f),
            size = Size(w * 0.72f, h * 0.24f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
        )
        // Padlock body.
        val lockW = w * 0.30f
        val lockH = h * 0.26f
        val lockLeft = w * 0.5f - lockW / 2
        val lockTop = h * 0.52f
        val lockColor = Color(0xFF0B1226)
        // Shackle (top arc).
        drawArc(
            color = lockColor,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(lockLeft + lockW * 0.18f, lockTop - lockH * 0.52f),
            size = Size(lockW * 0.64f, lockH * 0.95f),
            style = Stroke(width = w * 0.055f, cap = StrokeCap.Round),
        )
        drawRoundRect(
            color = lockColor,
            topLeft = Offset(lockLeft, lockTop),
            size = Size(lockW, lockH),
            cornerRadius = CornerRadius(w * 0.045f, w * 0.045f),
        )
        // Keyhole.
        drawCircle(
            color = Color(0xFF67E8F9),
            radius = w * 0.035f,
            center = Offset(w * 0.5f, lockTop + lockH * 0.42f),
        )
        drawRoundRect(
            color = Color(0xFF67E8F9),
            topLeft = Offset(w * 0.5f - w * 0.016f, lockTop + lockH * 0.48f),
            size = Size(w * 0.032f, lockH * 0.24f),
            cornerRadius = CornerRadius(w * 0.016f, w * 0.016f),
        )
    }
}

/** Rounded, translucent panel with a soft luminous gradient border. */
@Composable
fun LiquidPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    Surface(
        modifier = modifier
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.38f),
                        Color(0xFF22D3EE).copy(alpha = 0.30f),
                        Color(0xFFA78BFA).copy(alpha = 0.26f),
                    ),
                ),
                shape = shape,
            ),
        shape = shape,
        color = Color.White.copy(alpha = 0.07f),
        contentColor = Color.White,
    ) {
        content()
    }
}

/** Primary call-to-action: cyan→blue→violet gradient pill. */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color(0xFF06B6D4), Color(0xFF6366F1), Color(0xFFA855F7)),
                ),
            )
            .alpha(if (enabled && !busy) 1f else 0.55f)
            .clickable(enabled = enabled && !busy, onClick = onClick)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(text, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * The multicolour "G" — four arc segments in Google's brand colours plus the
 * horizontal bar. Recreated with primitives (simple, asset-free); swap for
 * Google's official drawable asset if the owner supplies one.
 */
@Composable
private fun GoogleG(modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        val stroke = size.width * 0.19f
        val topLeft = Offset(stroke / 2, stroke / 2)
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val style = Stroke(width = stroke, cap = StrokeCap.Butt)
        // Red (top), green (bottom-left), yellow (left), blue (right + bar).
        drawArc(Color(0xFFEA4335), startAngle = -78f, sweepAngle = 92f, useCenter = false, topLeft = topLeft, size = arcSize, style = style)
        drawArc(Color(0xFFFBBC05), startAngle = 168f, sweepAngle = 98f, useCenter = false, topLeft = topLeft, size = arcSize, style = style)
        drawArc(Color(0xFF34A853), startAngle = 92f, sweepAngle = 74f, useCenter = false, topLeft = topLeft, size = arcSize, style = style)
        drawArc(Color(0xFF4285F4), startAngle = 14f, sweepAngle = 76f, useCenter = false, topLeft = topLeft, size = arcSize, style = style)
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width / 2, size.height / 2),
            end = Offset(size.width - stroke / 2, size.height / 2),
            strokeWidth = stroke,
            cap = StrokeCap.Butt,
        )
    }
}

/** "Continue with Google" — white pill per Google branding guidance. */
@Composable
fun GoogleSignInButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    Surface(
        modifier = modifier
            .height(52.dp)
            .clickable(enabled = enabled && !busy, onClick = onClick)
            .semantics { role = Role.Button },
        shape = RoundedCornerShape(26.dp),
        color = Color.White,
        contentColor = Color(0xFF1F1F1F),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color(0xFF1F1F1F), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            } else {
                GoogleG()
                Spacer(Modifier.width(12.dp))
            }
            Text("Continue with Google", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        }
    }
}

/** Dark translucent text field used across the auth screens. */
@Composable
fun LiquidTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (isPassword && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (isPassword) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (visible) "Hide password" else "Show password",
                        tint = Color.White.copy(alpha = 0.7f),
                    )
                }
            }
        } else {
            null
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Color(0xFF22D3EE),
            unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedLabelColor = Color(0xFF67E8F9),
            unfocusedLabelColor = Color.White.copy(alpha = 0.65f),
            cursorColor = Color(0xFF22D3EE),
            disabledTextColor = Color.White.copy(alpha = 0.5f),
            disabledBorderColor = Color.White.copy(alpha = 0.15f),
            disabledLabelColor = Color.White.copy(alpha = 0.4f),
        ),
    )
}

/** Inline auth error with an explicit retry affordance. */
@Composable
fun AuthErrorBanner(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFFF87171).copy(alpha = 0.16f),
        contentColor = Color(0xFFFCA5A5),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = Color(0xFFFCA5A5))
            Spacer(Modifier.width(10.dp))
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onRetry) {
                Text("Retry", color = Color(0xFFFCA5A5), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Inline neutral notice (e.g. "reset link sent"). */
@Composable
fun AuthNoticeBanner(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF22D3EE).copy(alpha = 0.14f),
        contentColor = Color(0xFFA5F3FC),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Lock, contentDescription = null, tint = Color(0xFF67E8F9))
            Spacer(Modifier.width(10.dp))
            Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Demo-mode chip shown while the mock provider is active (honest labelling). */
@Composable
fun DemoModeChip(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = Color(0xFFFBBF24).copy(alpha = 0.16f),
        contentColor = Color(0xFFFDE68A),
    ) {
        Text(
            text = "DEMO SIGN-IN — Firebase not configured",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
