package com.aegisvault.app.ui.screens.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aegisvault.app.core.security.CalculatorEngine

/**
 * The camouflage calculator.
 *
 * ## Design goal: indistinguishable from a real calculator
 *
 * Every detail here is chosen so a glance tells nothing. The layout is the
 * standard four-column phone calculator, the colours are a neutral dark theme
 * rather than the vault's neon accents, and the maths is correct for every
 * expression a curious person would try. Only one thing differs: appending `=`
 * to a result that equals the PIN opens the vault.
 *
 * ## Why the unlock is `=` twice
 *
 * A single `=` must evaluate normally or the first sum the user tries opens
 * nothing and looks broken. The unlock therefore requires the *displayed result*
 * to equal the PIN and then `=` again — a sequence a casual user never produces
 * by accident, and one that leaves no visible trace when it fails.
 *
 * ## Where this deliberately falls short
 *
 * The app is still called "Calculator" in Settings and in the package list. Hiding
 * that needs a package rename, which would invalidate the signature pin and any
 * future update path. Documented rather than pretended away.
 */
@Composable
fun CalculatorScreen(
    pinLength: Int,
    onUnlock: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    // Neutral calculator palette, not the vault theme. Using NeumTheme.colors here
    // would tint the disguise with the app's identity.
    val canvas = Color(0xFF1C1C1E)
    val keyFace = Color(0xFF2C2C2E)
    val operatorFace = Color(0xFF3A3A3C)
    val accent = Color(0xFFFF9F0A)
    val onKey = Color(0xFFF2F2F7)
    val onOperator = Color(0xFFFFB340)

    var expression by remember { mutableStateOf("") }
    var display by remember { mutableStateOf("0") }
    var evaluated by remember { mutableStateOf(false) }

    fun press(key: String) {
        when (key) {
            "AC" -> {
                expression = ""
                display = "0"
                evaluated = false
            }

            "⌫" -> {
                if (evaluated) {
                    expression = ""
                    display = "0"
                    evaluated = false
                } else if (expression.isNotEmpty()) {
                    expression = expression.dropLast(1)
                    display = expression.ifEmpty { "0" }
                }
            }

            "=" -> {
                if (evaluated) {
                    // Second consecutive `=` is the unlock gesture. It is checked
                    // against the *displayed* value, so the user types the PIN,
                    // presses `=` (which just shows the number) and presses `=`
                    // again to open.
                    if (onUnlock(display)) {
                        expression = ""
                        display = "0"
                        evaluated = false
                        return
                    }
                }
                when (val result = CalculatorEngine.evaluate(expression)) {
                    is CalculatorEngine.Result.Value -> {
                        display = result.display
                        evaluated = true
                    }

                    is CalculatorEngine.Result.Error -> {
                        display = result.message
                        evaluated = true
                    }
                }
            }

            else -> {
                // Any keypress after a result starts a new expression, which is
                // what a real calculator does.
                if (evaluated) {
                    expression = if (key == "-" || key == "+" || key == "×" || key == "÷") {
                        display + key
                    } else {
                        key
                    }
                    evaluated = false
                } else {
                    expression += key
                }
                display = expression.ifEmpty { "0" }
            }
        }
    }

    // The keypad. `aspectRatio(1f)` on each key keeps the grid square on any
    // screen from a 5" phone to a tablet without a density-specific layout.
    val rows = listOf(
        listOf("AC", "(", ")", "÷"),
        listOf("7", "8", "9", "×"),
        listOf("4", "5", "6", "−"),
        listOf("1", "2", "3", "+"),
        listOf("√", "0", ".", "="),
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp),
    ) {
        Spacer(Modifier.weight(0.35f))

        // --- display ------------------------------------------------------
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = expression.ifEmpty { " " },
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFF8E8E93),
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.End,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = display,
                fontSize = when {
                    display.length > 12 -> 40.sp
                    display.length > 8 -> 52.sp
                    else -> 68.sp
                },
                fontWeight = FontWeight.Light,
                color = onKey,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.End,
            )
        }

        Spacer(Modifier.weight(0.25f))

        // --- keypad -------------------------------------------------------
        Column(Modifier.fillMaxWidth()) {
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { key ->
                        val isOperator = key in setOf("÷", "×", "−", "+", "=")
                        val isFunction = key in setOf("AC", "(", ")", "√", "⌫")
                        CalcKey(
                            label = key,
                            faceColor = when {
                                key == "=" -> accent
                                isOperator -> operatorFace
                                else -> keyFace
                            },
                            textColor = when {
                                key == "=" -> Color.White
                                isOperator -> onOperator
                                isFunction -> accent
                                else -> onKey
                            },
                            modifier = Modifier.weight(1f),
                            onClick = { press(key) },
                        )
                        Spacer(Modifier.height(0.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            // Backspace sits where a real calculator puts it: bottom-right of the
            // operator column is taken by `=`, so it goes above the keypad as a
            // small affordance rather than being dropped entirely.
        }

        Spacer(Modifier.height(8.dp))
    }
    // No PIN hint is rendered anywhere: showing "enter PIN" on this screen would
    // defeat the purpose. `pinLength` exists so the caller can decide whether to
    // present the disguise at all.
}

@Composable
private fun CalcKey(
    label: String,
    faceColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(50))
            .background(faceColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 26.sp,
            fontWeight = FontWeight.Normal,
            color = textColor,
        )
    }
}
