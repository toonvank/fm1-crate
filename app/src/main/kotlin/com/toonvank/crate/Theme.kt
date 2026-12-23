@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

// One variable font file: the weight has to be asked for.
@OptIn(ExperimentalTextApi::class)
private fun grotesk(w: FontWeight) = Font(R.font.space_grotesk, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
private val Grotesk = FontFamily(grotesk(FontWeight.Normal), grotesk(FontWeight.Medium), grotesk(FontWeight.Bold))

private val Dark = darkColorScheme(
    primary = Color(0xFFC6F05A), onPrimary = Color(0xFF243600), primaryContainer = Color(0xFF364E00), onPrimaryContainer = Color(0xFFD5FF6B),
    secondaryContainer = Color(0xFF3F4A2D), onSecondaryContainer = Color(0xFFDBE7C2),
    tertiary = Color(0xFFFFB59B), tertiaryContainer = Color(0xFF723523), onTertiaryContainer = Color(0xFFFFDBCF),
    background = Color(0xFF121410), surface = Color(0xFF121410), surfaceContainerLow = Color(0xFF1A1D17), surfaceContainer = Color(0xFF1E211A),
    surfaceContainerHigh = Color(0xFF292C24), surfaceContainerHighest = Color(0xFF34372E),
)
private val Light = lightColorScheme(
    primary = Color(0xFF486800), primaryContainer = Color(0xFFC6F05A), onPrimaryContainer = Color(0xFF131F00),
    tertiary = Color(0xFF8F4C37), tertiaryContainer = Color(0xFFFFDBCF),
)

/** The phone's own colours where Android offers them. */
@Composable
fun CrateTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
        dark -> Dark
        else -> Light
    }
    val t = Typography()
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = t.copy(
            displaySmall = t.displaySmall.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
            headlineLarge = t.headlineLarge.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
            headlineMedium = t.headlineMedium.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
            headlineSmall = t.headlineSmall.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
            titleLarge = t.titleLarge.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontFamily = Grotesk, fontWeight = FontWeight.Bold),
        ),
        content = content,
    )
}
