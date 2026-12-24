package dev.welles.weighttracker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

// The web app's calm palette (server Components/Layout/AppTheme.cs): green accent, neutral surfaces.
private val Light = lightColorScheme(
    primary = Color(0xFF2E7D5B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBDB),
    onPrimaryContainer = Color(0xFF0E3B28),
    secondary = Color(0xFF5F6F68),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E8E4),
    onSecondaryContainer = Color(0xFF1C2622),
    background = Color(0xFFF7F8F7),
    onBackground = Color(0xFF1C1F1E),
    surface = Color(0xFFF7F8F7),
    onSurface = Color(0xFF1C1F1E),
    onSurfaceVariant = Color(0xFF5F6663),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEEF1EF),
    surfaceContainerHigh = Color(0xFFE8ECEA),
    surfaceContainerHighest = Color(0xFFE2E6E4),
    outline = Color(0xFF8A928E),
    outlineVariant = Color(0xFFD5DAD7),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFCDADA),
    onErrorContainer = Color(0xFF5F1010),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF6FCF9F),
    onPrimary = Color(0xFF003920),
    primaryContainer = Color(0xFF1F5A40),
    onPrimaryContainer = Color(0xFFC4F0D8),
    secondary = Color(0xFFA3B5AD),
    onSecondary = Color(0xFF1C2622),
    secondaryContainer = Color(0xFF34403B),
    onSecondaryContainer = Color(0xFFDCE6E1),
    background = Color(0xFF121413),
    onBackground = Color(0xFFE6E9E7),
    surface = Color(0xFF121413),
    onSurface = Color(0xFFE6E9E7),
    onSurfaceVariant = Color(0xFFA3AAA6),
    surfaceContainerLowest = Color(0xFF0D0F0E),
    surfaceContainerLow = Color(0xFF1C1F1E),
    surfaceContainer = Color(0xFF202322),
    surfaceContainerHigh = Color(0xFF2A2D2C),
    surfaceContainerHighest = Color(0xFF343836),
    outline = Color(0xFF7D8581),
    outlineVariant = Color(0xFF3A3F3D),
    error = Color(0xFFEF6C6C),
    onError = Color(0xFF4A0000),
    errorContainer = Color(0xFF5C1A1A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** Material 3 with the web app's green palette, light or dark like the system. */
@Composable
fun WeightTrackerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** The health scores' colors, 1 (red) … 5 (green), as in the web app. */
val ScoreColors = listOf(Color(0xFFD32F2F), Color(0xFFF57C00), Color(0xFFF9A825), Color(0xFF7CB342), Color(0xFF2E7D32))

/** A change towards the target. */
val good: Color
    @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFF81C784) else Color(0xFF2E7D32)

/** Over the goal, away from the target. */
val bad: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error

/** Above the goal, but not by much. */
val warn: Color
    @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFFFFCA4D) else Color(0xFFB26A00)

/** A calorie level as text. */
val CalorieLevel.color: Color
    @Composable @ReadOnlyComposable get() = when (this) {
        CalorieLevel.Green -> good
        CalorieLevel.Yellow -> warn
        CalorieLevel.Red -> bad
    }

/** A calorie level as a bar: yellow can be brighter there than as text. */
val CalorieLevel.barColor: Color
    @Composable @ReadOnlyComposable get() = if (this == CalorieLevel.Yellow) Color(0xFFF9A825) else color

/** A calorie level as the tint of a calendar day, laid over its surface (the web app's .wt-cal-green …). */
val CalorieLevel.tint: Color
    get() = when (this) {
        CalorieLevel.Green -> Color(0xFF43A047).copy(alpha = 0.38f)
        CalorieLevel.Yellow -> Color(0xFFFDD835).copy(alpha = 0.5f)
        CalorieLevel.Red -> Color(0xFFE53935).copy(alpha = 0.42f)
    }
