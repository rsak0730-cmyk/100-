package com.aegisvault.app.ui.screens.auth

import android.app.Activity
import android.content.Context
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.aegisvault.app.ui.theme.NeumTheme
import com.aegisvault.app.ui.theme.TeleVaultColors
import com.aegisvault.app.ui.theme.TeleVaultType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Deep navy ground shared by the whole entry experience. */
val LiquidDeepNavy: Color = TeleVaultColors.bg

/**
 * OS animator scale (1 = normal, 0 = animations off). The user's
 * reduced-motion setting must freeze ambient motion (drifting glows,
 * particles, orbital rings, parallax).
 */
fun animatorDurationScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

/** True when the system asks for reduced motion (animations disabled). */
@Composable
fun rememberTeleVaultReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        TeleVaultAuthLogic.isReducedMotionScale(animatorDurationScale(context))
    }
}

/**
 * The entry screens are always-dark; in a light app theme the framework
 * would paint dark system-bar icons over the navy. Force light bars while
 * the entry experience is composed and restore the theme's appearance after.
 */
@Composable
fun TeleVaultDarkSystemBars() {
    val view = LocalView.current
    val palette = NeumTheme.colors
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        onDispose {
            controller?.apply {
                isAppearanceLightStatusBars = palette.isLight
                isAppearanceLightNavigationBars = palette.isLight
            }
        }
    }
}

private data class TeleVaultParticle(
    val x: Float,
    val y: Float,
    val radius: Float,
    val phase: Float,
    val tint: Color,
)

/**
 * Subtle starfield: a fixed, seeded set of tiny dots with a slow twinkle and
 * drift. Precomputed once (no per-frame allocation) and capped at 36 points
 * so entry-level GPUs (Galaxy A14 class) draw it in one cheap pass. Frozen
 * when reduced motion is on.
 */
@Composable
fun ParticleField(modifier: Modifier = Modifier, reducedMotion: Boolean = false) {
    val particles = remember {
        val random = Random(20261226)
        List(36) { index ->
            TeleVaultParticle(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = 0.0016f + random.nextFloat() * 0.0022f,
                phase = random.nextFloat() * (2f * PI.toFloat()),
                tint = if (index % 3 == 0) TeleVaultColors.cyan else Color.White,
            )
        }
    }
    val phase = if (reducedMotion) {
        0.8f
    } else {
        val transition = rememberInfiniteTransition(label = "particles")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 26_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "particle-phase",
        )
        animated
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (particle in particles) {
            val bob = if (reducedMotion) 0f else sin(phase + particle.phase) * h * 0.006f
            val twinkle = 0.30f + 0.35f * (0.5f + 0.5f * sin(phase * 1.7f + particle.phase * 2f))
            drawCircle(
                color = particle.tint.copy(alpha = twinkle),
                radius = particle.radius * min(w, h) * 3.2f,
                center = Offset(particle.x * w, particle.y * h + bob),
            )
        }
    }
}

/**
 * Two thin perspective rings with an orbiting sphere — the TELEVAULT orbital
 * motif, drawn natively (no asset, no per-frame allocation). Rotates slowly
 * unless reduced motion is on.
 */
@Composable
fun OrbitalRings(
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false,
    ringColor: Color = TeleVaultColors.cyan,
    accentColor: Color = TeleVaultColors.electricBlue,
) {
    val rotation = if (reducedMotion) {
        24f
    } else {
        val transition = rememberInfiniteTransition(label = "orbital-rings")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 34_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "ring-rotation",
        )
        animated
    }
    Canvas(modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val base = min(size.width, size.height)
        val strokeWidth = base * 0.006f

        fun ring(radiusX: Float, radiusY: Float, tilt: Float, color: Color, alpha: Float) {
            withTransform({ rotate(tilt, Offset(cx, cy)) }) {
                drawOval(
                    color = color.copy(alpha = alpha),
                    topLeft = Offset(cx - radiusX, cy - radiusY),
                    size = Size(radiusX * 2f, radiusY * 2f),
                    style = Stroke(width = strokeWidth),
                )
            }
        }
        ring(base * 0.47f, base * 0.30f, -16f + rotation * 0.12f, ringColor, 0.55f)
        ring(base * 0.39f, base * 0.235f, 12f - rotation * 0.08f, accentColor, 0.40f)

        // Orbiting sphere riding the outer ellipse.
        val angle = Math.toRadians(rotation.toDouble() - 16.0)
        val rx = base * 0.47f
        val ry = base * 0.30f
        val tiltRad = Math.toRadians(-16.0)
        val lx = (cos(angle) * rx).toFloat()
        val ly = (sin(angle) * ry).toFloat()
        val px = cx + (lx * cos(tiltRad) - ly * sin(tiltRad)).toFloat()
        val py = cy + (lx * sin(tiltRad) + ly * cos(tiltRad)).toFloat()
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(TeleVaultColors.cyan.copy(alpha = 0.95f), accentColor.copy(alpha = 0.55f)),
                center = Offset(px, py),
                radius = base * 0.045f,
            ),
            radius = base * 0.030f,
            center = Offset(px, py),
        )
    }
}

/**
 * Deep navy backdrop with three soft drifting glows (cyan, electric blue,
 * deep indigo) and an optional particle starfield. Glows are a handful of
 * large radial gradients per frame — no allocations in the draw loop — and
 * freeze entirely under reduced motion.
 */
@Composable
fun TeleVaultBackdrop(
    modifier: Modifier = Modifier,
    showParticles: Boolean = true,
    content: @Composable () -> Unit,
) {
    val reducedMotion = rememberTeleVaultReducedMotion()
    val phase = if (reducedMotion) {
        0.8f
    } else {
        val transition = rememberInfiniteTransition(label = "televault-backdrop")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 20_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "backdrop-phase",
        )
        animated
    }

    Box(modifier = modifier.background(TeleVaultColors.bg)) {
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
                w * 0.20f + sin(phase) * w * 0.06f,
                h * 0.16f + cos(phase * 0.9f) * h * 0.045f,
                w * 0.74f, TeleVaultColors.cyanDeep, 0.42f,
            )
            blob(
                w * 0.90f + cos(phase * 1.1f) * w * 0.05f,
                h * 0.38f + sin(phase * 0.8f) * h * 0.05f,
                w * 0.66f, TeleVaultColors.electricBlue, 0.40f,
            )
            blob(
                w * 0.55f + sin(phase * 0.7f + 2f) * w * 0.07f,
                h * 1.02f + cos(phase) * h * 0.04f,
                w * 0.85f, Color(0xFF1D4ED8), 0.34f,
            )
            // Fine top sheen for depth.
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = 0.045f), Color.Transparent),
                    endY = h * 0.32f,
                ),
                size = Size(w, h * 0.32f),
            )
        }
        if (showParticles) {
            ParticleField(Modifier.fillMaxSize(), reducedMotion = reducedMotion)
        }
        content()
    }
}

/**
 * TELEVAULT emblem drawn with primitives: a gradient shield with a keyhole
 * cut-out inside a broken orbital ring and its satellite sphere. Crisp at
 * every size and asset-free; the richer rendered emblem artwork is used for
 * the large login header.
 */
@Composable
fun TeleVaultEmblem(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val base = min(w, h)

        // Halo.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    TeleVaultColors.electricBlue.copy(alpha = 0.20f),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = base * 0.52f,
            ),
            radius = base * 0.52f,
            center = Offset(cx, cy),
        )

        // Broken orbital ring.
        val ringInset = base * 0.045f
        drawArc(
            color = TeleVaultColors.cyan.copy(alpha = 0.85f),
            startAngle = -38f,
            sweepAngle = 252f,
            useCenter = false,
            topLeft = Offset(ringInset, ringInset),
            size = Size(w - ringInset * 2f, h - ringInset * 2f),
            style = Stroke(width = base * 0.038f, cap = StrokeCap.Round),
        )
        // Satellite sphere at the arc end.
        val endAngle = Math.toRadians((-38.0 + 252.0))
        val ringRadius = base / 2f - ringInset
        drawCircle(
            color = TeleVaultColors.cyan,
            radius = base * 0.052f,
            center = Offset(
                cx + (cos(endAngle) * ringRadius).toFloat(),
                cy + (sin(endAngle) * ringRadius).toFloat(),
            ),
        )

        // Shield body.
        val shield = Path().apply {
            moveTo(cx, h * 0.16f)
            lineTo(w * 0.76f, h * 0.26f)
            cubicTo(w * 0.76f, h * 0.52f, w * 0.70f, h * 0.72f, cx, h * 0.88f)
            cubicTo(w * 0.30f, h * 0.72f, w * 0.24f, h * 0.52f, w * 0.24f, h * 0.26f)
            close()
        }
        drawPath(
            path = shield,
            brush = Brush.verticalGradient(
                colors = listOf(TeleVaultColors.electricBlue, TeleVaultColors.cyanDeep),
                startY = h * 0.16f,
                endY = h * 0.88f,
            ),
        )
        // Keyhole cut-out (page colour over the shield).
        drawCircle(
            color = TeleVaultColors.bg,
            radius = base * 0.070f,
            center = Offset(cx, h * 0.44f),
        )
        val keyhole = Path().apply {
            moveTo(cx - base * 0.038f, h * 0.49f)
            lineTo(cx + base * 0.038f, h * 0.49f)
            lineTo(cx + base * 0.062f, h * 0.68f)
            lineTo(cx - base * 0.062f, h * 0.68f)
            close()
        }
        drawPath(keyhole, TeleVaultColors.bg)
    }
}

/**
 * Generated 3D artwork (WebP, `drawable-nodpi`) presented in a rounded,
 * hairline-bordered frame. The caller controls the aspect via the modifier
 * (match the source image's aspect from `FONTS_AND_ARTWORK.md`).
 */
@Composable
fun TeleVaultArtwork(
    @DrawableRes resId: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 28.dp,
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .clip(shape)
            .background(TeleVaultColors.bgElevated)
            .border(1.dp, TeleVaultColors.borderGradient(), shape),
    ) {
        Image(
            painter = painterResource(resId),
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

/** Tactile press feedback: a slight scale-down while pressed. */
@Composable
private fun Modifier.teleVaultPressScale(interaction: InteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "press-scale",
    )
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

/**
 * Primary action: electric-blue → cyan gradient pill with a busy spinner.
 * Minimum height 54dp keeps a ≥48dp touch target at any font scale.
 */
@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    busyText: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(54.dp)
            .teleVaultPressScale(interaction)
            .clip(RoundedCornerShape(18.dp))
            .background(TeleVaultColors.primaryGradient())
            .alpha(if (enabled && !busy) 1f else 0.55f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !busy,
                onClick = onClick,
            )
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
            Text(
                text = if (busy && busyText != null) busyText else text,
                color = Color.White,
                style = TeleVaultType.button,
            )
        }
    }
}

/** Secondary glass action for quieter choices. */
@Composable
fun GlassSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        modifier = modifier
            .height(54.dp)
            .teleVaultPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .semantics { role = Role.Button },
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.07f),
        contentColor = TeleVaultColors.textPrimary,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, Color.White.copy(alpha = 0.20f),
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, style = TeleVaultType.button)
        }
    }
}

/**
 * The multicolour "G" — four arc segments in Google's brand colours plus the
 * horizontal bar, drawn with primitives (asset-free).
 */
@Composable
private fun GoogleGMark(modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        val stroke = size.width * 0.19f
        val topLeft = Offset(stroke / 2, stroke / 2)
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val style = Stroke(width = stroke, cap = StrokeCap.Butt)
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
fun GoogleLoginButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        modifier = modifier
            .height(54.dp)
            .teleVaultPressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !busy,
                onClick = onClick,
            )
            .semantics { role = Role.Button },
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        contentColor = Color(0xFF1F1F1F),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color(0xFF1F1F1F),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
            } else {
                GoogleGMark()
                Spacer(Modifier.width(12.dp))
            }
            Text("Continue with Google", style = TeleVaultType.button.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
        }
    }
}

/**
 * Dark translucent text field for the entry screens: floating label,
 * optional supporting hint, error state, and an animated show/hide toggle
 * for password fields (state hoisted via [passwordState] so the behaviour
 * is unit-testable).
 */
@Composable
fun AuthenticationTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    passwordState: PasswordVisibilityState? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    onKeyboardAction: () -> Unit = {},
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
) {
    val visibility = remember(passwordState) { passwordState ?: PasswordVisibilityState() }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = TeleVaultType.caption) },
        modifier = modifier,
        enabled = enabled,
        isError = isError,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        textStyle = TeleVaultType.body.copy(color = TeleVaultColors.textPrimary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onKeyboardAction() },
            onNext = { onKeyboardAction() },
        ),
        visualTransformation = if (isPassword && visibility.obscured) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        supportingText = supportingText?.let { hint ->
            {
                Text(
                    text = hint,
                    style = TeleVaultType.caption,
                    color = if (isError) TeleVaultColors.error else TeleVaultColors.textMuted,
                )
            }
        },
        trailingIcon = if (isPassword) {
            {
                IconButton(
                    onClick = { visibility.toggle() },
                    modifier = Modifier.size(48.dp),
                ) {
                    AnimatedContent(
                        targetState = visibility.visible,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "password-visibility",
                    ) { shown ->
                        Icon(
                            imageVector = if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = visibility.toggleContentDescription(),
                            tint = TeleVaultColors.textSecondary,
                        )
                    }
                }
            }
        } else {
            null
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = TeleVaultColors.cyanDeep,
            unfocusedBorderColor = Color.White.copy(alpha = 0.20f),
            disabledBorderColor = Color.White.copy(alpha = 0.12f),
            errorBorderColor = TeleVaultColors.error,
            focusedContainerColor = Color.White.copy(alpha = 0.055f),
            unfocusedContainerColor = Color.White.copy(alpha = 0.045f),
            disabledContainerColor = Color.Transparent,
            errorContainerColor = Color.White.copy(alpha = 0.045f),
            cursorColor = TeleVaultColors.cyan,
            errorCursorColor = TeleVaultColors.error,
            focusedTextColor = TeleVaultColors.textPrimary,
            unfocusedTextColor = TeleVaultColors.textPrimary,
            disabledTextColor = TeleVaultColors.textMuted,
            errorTextColor = TeleVaultColors.textPrimary,
            focusedLabelColor = TeleVaultColors.cyan,
            unfocusedLabelColor = TeleVaultColors.textSecondary,
            disabledLabelColor = TeleVaultColors.textMuted,
            errorLabelColor = TeleVaultColors.error,
        ),
    )
}

/** Inline auth error with an explicit retry affordance. Announced assertively. */
@Composable
fun AuthErrorBanner(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Assertive
        },
        shape = RoundedCornerShape(16.dp),
        color = TeleVaultColors.error.copy(alpha = 0.14f),
        contentColor = TeleVaultColors.error,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = TeleVaultColors.error)
            Spacer(Modifier.width(10.dp))
            Text(
                message,
                modifier = Modifier.weight(1f),
                style = TeleVaultType.caption.copy(fontSize = androidx.compose.ui.unit.sp(13f)),
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry) {
                    Text(
                        "Retry",
                        color = TeleVaultColors.error,
                        style = TeleVaultType.link,
                    )
                }
            }
        }
    }
}

/** Inline neutral notice (e.g. "reset link sent"). Announced politely. */
@Composable
fun AuthNoticeBanner(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Polite
        },
        shape = RoundedCornerShape(16.dp),
        color = TeleVaultColors.cyanDeep.copy(alpha = 0.13f),
        contentColor = TeleVaultColors.cyan,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Lock, contentDescription = null, tint = TeleVaultColors.cyan)
            Spacer(Modifier.width(10.dp))
            Text(message, style = TeleVaultType.caption.copy(fontSize = androidx.compose.ui.unit.sp(13f)))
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
            style = TeleVaultType.caption,
        )
    }
}
