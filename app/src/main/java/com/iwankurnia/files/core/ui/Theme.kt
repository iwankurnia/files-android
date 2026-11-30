package com.iwankurnia.files.core.ui

import android.content.res.Resources
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.iwankurnia.files.core.data.ThemeMode
import com.iwankurnia.files.core.model.FileKind

/*
 * Colours come from the system: Material You dynamic colour from the wallpaper, light or dark from
 * the phone setting (or the in-app override). Apricot is only the fallback where dynamic colour is
 * missing, matching the design canvas's sample wallpaper. Same family as Gallery and Weather.
 */

private val ApricotDark = darkColorScheme(
    primary = Color(0xFFFFB68A), onPrimary = Color(0xFF3A1D0B),
    primaryContainer = Color(0xFF5A3420), onPrimaryContainer = Color(0xFFFFDCC6),
    secondary = Color(0xFFE5BFA9), onSecondary = Color(0xFF432B1C),
    secondaryContainer = Color(0xFF5C4131), onSecondaryContainer = Color(0xFFFFDCC6),
    tertiary = Color(0xFFCAC98E), onTertiary = Color(0xFF323205),
    background = Color(0xFF101314), onBackground = Color(0xFFEEF0F1),
    surface = Color(0xFF101314), onSurface = Color(0xFFEEF0F1),
    surfaceVariant = Color(0xFF24282B), onSurfaceVariant = Color(0xFFA9B0B5),
    surfaceContainerLowest = Color(0xFF0B0E0F), surfaceContainerLow = Color(0xFF16191A),
    surfaceContainer = Color(0xFF1A1D1F), surfaceContainerHigh = Color(0xFF24282B),
    surfaceContainerHighest = Color(0xFF2E3236),
    outline = Color(0xFF8A9297), outlineVariant = Color(0xFF3A3E42),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

private val ApricotLight = lightColorScheme(
    primary = Color(0xFF9A4F24), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBC9), onPrimaryContainer = Color(0xFF331200),
    secondary = Color(0xFF765848), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBC9), onSecondaryContainer = Color(0xFF2B160A),
    tertiary = Color(0xFF636032), onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFBF8F6), onBackground = Color(0xFF1C1B1C),
    surface = Color(0xFFFBF8F6), onSurface = Color(0xFF1C1B1C),
    surfaceVariant = Color(0xFFECE6E2), onSurfaceVariant = Color(0xFF5F5A5C),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF7F2EF),
    surfaceContainer = Color(0xFFF3EEEB), surfaceContainerHigh = Color(0xFFECE6E2),
    surfaceContainerHighest = Color(0xFFE4DDD9),
    outline = Color(0xFF7A7375), outlineVariant = Color(0xFFD8D0CB),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

/**
 * The phone's own fonts (Iwan, 2026-11-30: "using system font instead of their own font").
 * Android publishes the device's headline and body families as config_headlineFontFamily and
 * config_bodyFontFamily: Google Sans on a Pixel, Samsung's font on a Galaxy. Phones without them,
 * and previews, get the platform default sans.
 */
object SystemFonts {
    val headline: FontFamily by lazy { family("config_headlineFontFamily") }
    val body: FontFamily by lazy { family("config_bodyFontFamily") }

    private val weights = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)

    // One Font per weight: a family built from a single Typeface would draw every weight as regular.
    private fun family(key: String): FontFamily = runCatching {
        val res = Resources.getSystem()
        val id = res.getIdentifier(key, "string", "android")
        val name = if (id != 0) res.getString(id) else ""
        if (name.isBlank()) FontFamily.Default
        else FontFamily(weights.map { Font(DeviceFontFamilyName(name), weight = it) })
    }.getOrDefault(FontFamily.Default)
}

/** Big, heavy headlines in the Material 3 Expressive spirit, all in the phone's own fonts. */
private fun filesTypography(headline: FontFamily, body: FontFamily) = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = headline),
        displayMedium = displayMedium.copy(fontFamily = headline),
        displaySmall = displaySmall.copy(fontFamily = headline, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
        // One UI sized page title; ScreenTitle gives it the tall space above (see TitleSpace).
        headlineLarge = TextStyle(fontFamily = headline, fontSize = 52.sp, lineHeight = 56.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
        headlineMedium = TextStyle(fontFamily = headline, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp),
        headlineSmall = TextStyle(fontFamily = headline, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontFamily = headline, fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontFamily = body, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontFamily = body),
        bodyLarge = bodyLarge.copy(fontFamily = body),
        bodyMedium = bodyMedium.copy(fontFamily = body),
        bodySmall = bodySmall.copy(fontFamily = body),
        labelLarge = labelLarge.copy(fontFamily = body),
        labelMedium = labelMedium.copy(fontFamily = body),
        labelSmall = labelSmall.copy(fontFamily = body),
    )
}

private val FilesTypography by lazy { filesTypography(SystemFonts.headline, SystemFonts.body) }
private val PreviewTypography = filesTypography(FontFamily.Default, FontFamily.Default)

/** A container colour and the colour drawn on it. Always use them as a pair. */
@Immutable
data class Tone(val container: Color, val content: Color)

/**
 * Fixed per-type colours for file icons (the canvas's type palette). They differ in lightness as
 * well as hue, and each pair passes 4.5:1, in dark and light.
 */
@Immutable
class KindColors(private val dark: Boolean) {
    fun of(kind: FileKind, scheme: ColorScheme): Tone = when (kind) {
        FileKind.FOLDER -> Tone(scheme.primaryContainer, scheme.onPrimaryContainer)
        FileKind.IMAGE -> t(0xFF1F3A4F, 0xFFA6D4FF, 0xFFD9ECFF, 0xFF11466E)
        FileKind.VIDEO -> t(0xFF4A2236, 0xFFFFB3CF, 0xFFFFD9E6, 0xFF7A1F48)
        FileKind.AUDIO, FileKind.EBOOK -> t(0xFF3A2D52, 0xFFD6C2FF, 0xFFEBDFFF, 0xFF4B2F7D)
        FileKind.DOC -> t(0xFF22355A, 0xFFB0C8FF, 0xFFDBE4FF, 0xFF1D3A7A)
        FileKind.PDF -> t(0xFF55261C, 0xFFFFB59F, 0xFFFFDCD2, 0xFF8A2D16)
        FileKind.SHEET -> t(0xFF1F4128, 0xFFA6DCAE, 0xFFD4F0D9, 0xFF1D5A2B)
        FileKind.SLIDES, FileKind.ARCHIVE -> t(0xFF4A3A12, 0xFFFFD46B, 0xFFFFEFC2, 0xFF6B4C00)
        FileKind.APK -> t(0xFF2C4220, 0xFFBFE39A, 0xFFDFF2C9, 0xFF36561A)
        FileKind.TEXT, FileKind.OTHER -> t(0xFF2E3236, 0xFFD0D6DA, 0xFFE8EAEC, 0xFF3D4347)
    }

    /** Bright mark colour for bars and legends (Clean up's storage bar). */
    fun mark(kind: FileKind, scheme: ColorScheme): Color = of(kind, scheme).let { if (kind == FileKind.FOLDER) scheme.primary else it.content }

    private fun t(dc: Long, dt: Long, lc: Long, lt: Long) =
        if (dark) Tone(Color(dc), Color(dt)) else Tone(Color(lc), Color(lt))
}

/** True when the current scheme is dark; screens use it for scrims and status-bar icons. */
val LocalIsDark = staticCompositionLocalOf { true }
val LocalKindColors = staticCompositionLocalOf { KindColors(true) }

@Composable
fun FilesTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    // minSdk is 31, so dynamic colour is always there; the apricot schemes are kept for previews and tests.
    val scheme: ColorScheme = runCatching {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }.getOrElse { if (dark) ApricotDark else ApricotLight }
    CompositionLocalProvider(LocalIsDark provides dark, LocalKindColors provides KindColors(dark)) {
        MaterialTheme(colorScheme = scheme, typography = FilesTypography, content = content)
    }
}

@Composable
fun FilesPreviewTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalIsDark provides dark, LocalKindColors provides KindColors(dark)) {
        MaterialTheme(colorScheme = if (dark) ApricotDark else ApricotLight, typography = PreviewTypography, content = content)
    }
}
