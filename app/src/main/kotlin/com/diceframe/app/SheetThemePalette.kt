package com.diceframe.app

import kotlin.math.roundToInt

/**
 * Page palette snapshot reported by `webview-theme.js` whenever the WebView
 * theme (`dark` / `light`) or skin (`midnight`, `royal`, `jade`, `crimson`, `cyber`, `eldritch`, etc.) changes.
 */
data class PageThemeSnapshot(
    val bgHex: String = "",
    val isLight: Boolean = false,
    val surfaceHex: String = "",
    val cardHex: String = "",
    val accentHex: String = "",
    val textHex: String = "",
    val borderHex: String = "",
)

/** Resolved ARGB color tokens used by native bottom sheets and dialogs. */
data class SheetColors(
    val isLight: Boolean,
    val surface: Int,
    val card: Int,
    val accentCard: Int,
    val inputBg: Int,
    val border: Int,
    val tileAccentBorder: Int,
    val rowAccentBorder: Int,
    val accentText: Int,
    val accentBadge: Int,
    val primaryText: Int,
    val secondaryText: Int,
    val hintText: Int,
    val dangerText: Int,
    val dangerBadge: Int,
    val primaryButtonBg: Int,
    val primaryButtonText: Int,
    val handle: Int,
    val closeButton: Int,
    val ripple: Int,
)

/** Resolved ARGB color tokens for the draggable floating control button. */
data class FloatingButtonColors(
    val surface: Int,
    val border: Int,
    val icon: Int,
    val badgeBorder: Int,
)

/**
 * Pure-Kotlin color resolver that adapts native Android host chrome to any DiceFrame WebView skin.
 *
 * Uses integer ARGB math (no `android.graphics.Color` dependency) so palette derivation
 * and contrast rules are directly unit-testable on the JVM.
 */
object SheetThemePalette {

    private const val FALLBACK_DARK_BG = 0xFF120F0C.toInt()
    private const val FALLBACK_LIGHT_BG = 0xFFF4F1EA.toInt()

    val DARK_DEFAULT = SheetColors(
        isLight = false,
        surface = 0xFF181410.toInt(),
        card = 0xFF221C16.toInt(),
        accentCard = 0xFF2C2315.toInt(),
        inputBg = 0xFF120F0C.toInt(),
        border = 0xFF3B3126.toInt(),
        tileAccentBorder = 0x99D8AD52.toInt(),
        rowAccentBorder = 0x66D8AD52.toInt(),
        accentText = 0xFFD8AD52.toInt(),
        accentBadge = 0x2ED8AD52,
        primaryText = 0xFFF3ECE1.toInt(),
        secondaryText = 0xFFA69B8A.toInt(),
        hintText = 0xFF6E6457.toInt(),
        dangerText = 0xFFF87171.toInt(),
        dangerBadge = 0x2BF87171,
        primaryButtonBg = 0xFFD8AD52.toInt(),
        primaryButtonText = 0xFF17120B.toInt(),
        handle = 0xFF4A4034.toInt(),
        closeButton = 0xFF1F1A14.toInt(),
        ripple = 0x28D8AD52,
    )

    val LIGHT_DEFAULT = SheetColors(
        isLight = true,
        surface = 0xFFFFF9EE.toInt(),
        card = 0xFFFFFCF5.toInt(),
        accentCard = 0xFFF4E6CF.toInt(),
        inputBg = 0xFFFFFDF8.toInt(),
        border = 0xFFDED1BD.toInt(),
        tileAccentBorder = 0xFFB29467.toInt(),
        rowAccentBorder = 0xFFC0A579.toInt(),
        accentText = 0xFF694211.toInt(),
        accentBadge = 0xFFEAD4AE.toInt(),
        primaryText = 0xFF282018.toInt(),
        secondaryText = 0xFF635340.toInt(),
        hintText = 0xFF9A8870.toInt(),
        dangerText = 0xFF9B2929.toInt(),
        dangerBadge = 0xFFF8DEDA.toInt(),
        primaryButtonBg = 0xFF694211.toInt(),
        primaryButtonText = 0xFFFFF9EE.toInt(),
        handle = 0xFFA08D72.toInt(),
        closeButton = 0xFFF1E8D8.toInt(),
        ripple = 0x22694211,
    )

    fun parseHexColor(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        if (!trimmed.startsWith("#")) return null
        val hex = trimmed.substring(1)
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    fun resolveSheetColors(snapshot: PageThemeSnapshot): SheetColors {
        val base = if (snapshot.isLight) LIGHT_DEFAULT else DARK_DEFAULT
        val parsedBg = parseHexColor(snapshot.bgHex)
        val parsedSurface = parseHexColor(snapshot.surfaceHex)
        val parsedCard = parseHexColor(snapshot.cardHex)
        val parsedAccent = parseHexColor(snapshot.accentHex)
        val parsedText = parseHexColor(snapshot.textHex)
        val parsedBorder = parseHexColor(snapshot.borderHex)

        if (listOf(parsedSurface, parsedCard, parsedAccent, parsedBg).all { it == null }) {
            return base
        }

        val bg = parsedBg ?: if (snapshot.isLight) FALLBACK_LIGHT_BG else FALLBACK_DARK_BG
        val surface = parsedSurface ?: blend(bg, if (snapshot.isLight) 0xFFFFFFFF.toInt() else 0xFF242424.toInt(), 0.25f)
        val card = parsedCard ?: blend(surface, 0xFFFFFFFF.toInt(), if (snapshot.isLight) 0.45f else 0.06f)
        val inputBg = if (snapshot.isLight) blend(surface, 0xFFFFFFFF.toInt(), 0.65f) else blend(bg, 0xFF000000.toInt(), 0.18f)
        val primaryText = parsedText ?: base.primaryText
        val secondaryText = blend(primaryText, surface, if (snapshot.isLight) 0.34f else 0.36f)
        val hintText = blend(primaryText, surface, if (snapshot.isLight) 0.56f else 0.58f)
        val border = parsedBorder ?: blend(primaryText, surface, if (snapshot.isLight) 0.80f else 0.82f)
        val accent = parsedAccent ?: base.accentText

        val accentCard = blend(card, accent, if (snapshot.isLight) 0.12f else 0.14f)
        val accentBadge = withAlpha(accent, if (snapshot.isLight) 0x26 else 0x30)
        val tileAccentBorder = withAlpha(accent, if (snapshot.isLight) 0x8C else 0x99)
        val rowAccentBorder = withAlpha(accent, if (snapshot.isLight) 0x66 else 0x6E)
        val primaryBtnText = if (relativeLuminance(accent) > 0.48) 0xFF14110D.toInt() else 0xFFFFFBF4.toInt()
        val handle = blend(primaryText, surface, if (snapshot.isLight) 0.64f else 0.72f)
        val closeButton = blend(surface, primaryText, if (snapshot.isLight) 0.06f else 0.05f)
        val ripple = withAlpha(accent, if (snapshot.isLight) 0x24 else 0x2C)

        return SheetColors(
            isLight = snapshot.isLight,
            surface = opaque(surface),
            card = opaque(card),
            accentCard = opaque(accentCard),
            inputBg = opaque(inputBg),
            border = opaque(border),
            tileAccentBorder = tileAccentBorder,
            rowAccentBorder = rowAccentBorder,
            accentText = opaque(accent),
            accentBadge = accentBadge,
            primaryText = opaque(primaryText),
            secondaryText = opaque(secondaryText),
            hintText = opaque(hintText),
            dangerText = base.dangerText,
            dangerBadge = base.dangerBadge,
            primaryButtonBg = opaque(accent),
            primaryButtonText = primaryBtnText,
            handle = opaque(handle),
            closeButton = opaque(closeButton),
            ripple = ripple,
        )
    }

    fun resolveFloatingColors(snapshot: PageThemeSnapshot): FloatingButtonColors {
        val sheet = resolveSheetColors(snapshot)
        return FloatingButtonColors(
            surface = withAlpha(sheet.surface, if (snapshot.isLight) 0xEE else 0xD4),
            border = withAlpha(sheet.accentText, if (snapshot.isLight) 0x9E else 0x8C),
            icon = sheet.accentText,
            badgeBorder = sheet.surface,
        )
    }

    internal fun relativeLuminance(argb: Int): Double {
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    internal fun withAlpha(argb: Int, alphaByte: Int): Int {
        val clamped = alphaByte.coerceIn(0, 255)
        return (clamped shl 24) or (argb and 0x00FFFFFF)
    }

    internal fun opaque(argb: Int): Int = 0xFF000000.toInt() or (argb and 0x00FFFFFF)

    internal fun blend(from: Int, to: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r1 = (from ushr 16) and 0xFF
        val g1 = (from ushr 8) and 0xFF
        val b1 = from and 0xFF
        val r2 = (to ushr 16) and 0xFF
        val g2 = (to ushr 8) and 0xFF
        val b2 = to and 0xFF
        val r = (r1 + (r2 - r1) * t).roundToInt().coerceIn(0, 255)
        val g = (g1 + (g2 - g1) * t).roundToInt().coerceIn(0, 255)
        val b = (b1 + (b2 - b1) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
