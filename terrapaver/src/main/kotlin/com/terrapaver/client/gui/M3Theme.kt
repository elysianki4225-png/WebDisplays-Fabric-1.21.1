package com.terrapaver.client.gui

data class M3Palette(
    val name: String,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val surface: Int,
    val surfaceLow: Int,
    val surfaceContainer: Int,
    val surfaceHigh: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val error: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val card: Int,
    val cardShadow: Int,
    val isDark: Boolean,
    val glowA: Int,
    val glowB: Int,
    val glowC: Int,
    val glassTop: Int,
    val glassBottom: Int,
    val cardTop: Int,
    val cardBottom: Int,
    val rimHighlight: Int,
    val sheen: Int
)

object M3Theme {
    // 0: Frost Crystal (Aero Sapphire Frosted Glass)
    val FROST_CRYSTAL = M3Palette(
        name = "Frost Crystal",
        primary = 0xFF0A84FF.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xB8CFE6FF.toInt(),
        onPrimaryContainer = 0xFF003266.toInt(),
        secondary = 0xFF38BDF8.toInt(),
        secondaryContainer = 0x9CD9EEFF.toInt(),
        onSecondaryContainer = 0xFF0B3556.toInt(),
        tertiary = 0xFF6366F1.toInt(),
        surface = 0xCCF2F7FF.toInt(),
        surfaceLow = 0x99FFFFFF.toInt(),
        surfaceContainer = 0xA8E7F1FF.toInt(),
        surfaceHigh = 0xB8D8E7FA.toInt(),
        onSurface = 0xFF0F172A.toInt(),
        onSurfaceVariant = 0xFF334155.toInt(),
        outline = 0xB07D95B5.toInt(),
        outlineVariant = 0x99FFFFFF.toInt(),
        error = 0xFFDC2626.toInt(),
        errorContainer = 0xD4FEE2E2.toInt(),
        onErrorContainer = 0xFF7F1D1D.toInt(),
        card = 0xADFFFFFF.toInt(),
        cardShadow = 0x240F1E3A,
        isDark = false,
        glowA = 0xFF38BDF8.toInt(),
        glowB = 0xFF818CF8.toInt(),
        glowC = 0xFF22D3EE.toInt(),
        glassTop = 0xD4F6FAFF.toInt(),
        glassBottom = 0xBEE4EFFC.toInt(),
        cardTop = 0xBFFFFFFF.toInt(),
        cardBottom = 0x8CEAF3FF.toInt(),
        rimHighlight = 0xE6FFFFFF.toInt(),
        sheen = 0x38FFFFFF
    )

    // 1: Aurora Violet (Luminous Lavender Glass)
    val AURORA_VIOLET = M3Palette(
        name = "Aurora Glass",
        primary = 0xFF7C3AED.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xBCE7DCFF.toInt(),
        onPrimaryContainer = 0xFF2E1065.toInt(),
        secondary = 0xFFA855F7.toInt(),
        secondaryContainer = 0xA4EFE4FF.toInt(),
        onSecondaryContainer = 0xFF3B1A6E.toInt(),
        tertiary = 0xFFEC4899.toInt(),
        surface = 0xCCF6F2FF.toInt(),
        surfaceLow = 0x99FFFFFF.toInt(),
        surfaceContainer = 0xA8ECE4FF.toInt(),
        surfaceHigh = 0xB8DFD2FA.toInt(),
        onSurface = 0xFF1E1338.toInt(),
        onSurfaceVariant = 0xFF473A66.toInt(),
        outline = 0xB08D7CB0.toInt(),
        outlineVariant = 0x99FFFFFF.toInt(),
        error = 0xFFDC2626.toInt(),
        errorContainer = 0xD4FEE2E2.toInt(),
        onErrorContainer = 0xFF7F1D1D.toInt(),
        card = 0xADFFFFFF.toInt(),
        cardShadow = 0x261B0D3D,
        isDark = false,
        glowA = 0xFFA855F7.toInt(),
        glowB = 0xFFEC4899.toInt(),
        glowC = 0xFF60A5FA.toInt(),
        glassTop = 0xD4F9F5FF.toInt(),
        glassBottom = 0xBEECE2FC.toInt(),
        cardTop = 0xBFFFFFFF.toInt(),
        cardBottom = 0x8CF1EAFF.toInt(),
        rimHighlight = 0xE6FFFFFF.toInt(),
        sheen = 0x38FFFFFF
    )

    // 2: Jade Mist (Emerald-Aqua Frosted Glass)
    val JADE_MIST = M3Palette(
        name = "Jade Mist",
        primary = 0xFF0D9488.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xBCBFF2EA.toInt(),
        onPrimaryContainer = 0xFF043A35.toInt(),
        secondary = 0xFF14B8A6.toInt(),
        secondaryContainer = 0xA4D5F6F0.toInt(),
        onSecondaryContainer = 0xFF0B423D.toInt(),
        tertiary = 0xFF0284C7.toInt(),
        surface = 0xCCEEFAF7.toInt(),
        surfaceLow = 0x99FFFFFF.toInt(),
        surfaceContainer = 0xA8DFF5EF.toInt(),
        surfaceHigh = 0xB8CCEBE3.toInt(),
        onSurface = 0xFF0D2824.toInt(),
        onSurfaceVariant = 0xFF33554F.toInt(),
        outline = 0xB06E9C94.toInt(),
        outlineVariant = 0x99FFFFFF.toInt(),
        error = 0xFFDC2626.toInt(),
        errorContainer = 0xD4FEE2E2.toInt(),
        onErrorContainer = 0xFF7F1D1D.toInt(),
        card = 0xADFFFFFF.toInt(),
        cardShadow = 0x24072924,
        isDark = false,
        glowA = 0xFF2DD4BF.toInt(),
        glowB = 0xFF38BDF8.toInt(),
        glowC = 0xFF34D399.toInt(),
        glassTop = 0xD4F2FCF9.toInt(),
        glassBottom = 0xBEDEF5EE.toInt(),
        cardTop = 0xBFFFFFFF.toInt(),
        cardBottom = 0x8CE7F9F4.toInt(),
        rimHighlight = 0xE6FFFFFF.toInt(),
        sheen = 0x38FFFFFF
    )

    // 3: Obsidian Smoked Glass (Dark Translucent Frosted Glass)
    val OBSIDIAN_GLASS = M3Palette(
        name = "Obsidian Glass",
        primary = 0xFF38BDF8.toInt(),
        onPrimary = 0xFF062033.toInt(),
        primaryContainer = 0x9E0E4F7A.toInt(),
        onPrimaryContainer = 0xFFD9F2FF.toInt(),
        secondary = 0xFF818CF8.toInt(),
        secondaryContainer = 0x8F1E3254.toInt(),
        onSecondaryContainer = 0xFFE0ECFF.toInt(),
        tertiary = 0xFF34D399.toInt(),
        surface = 0xCC0F172A.toInt(),
        surfaceLow = 0x8A1E293B.toInt(),
        surfaceContainer = 0x991E2D45.toInt(),
        surfaceHigh = 0xA8283B57.toInt(),
        onSurface = 0xFFF1F5F9.toInt(),
        onSurfaceVariant = 0xFFB6C6DC.toInt(),
        outline = 0x9964748B.toInt(),
        outlineVariant = 0x4DFFFFFF.toInt(),
        error = 0xFFF87171.toInt(),
        errorContainer = 0xB87F1D1D.toInt(),
        onErrorContainer = 0xFFFEE2E2.toInt(),
        card = 0x991B273D.toInt(),
        cardShadow = 0x48020617,
        isDark = true,
        glowA = 0xFF0EA5E9.toInt(),
        glowB = 0xFF8B5CF6.toInt(),
        glowC = 0xFF10B981.toInt(),
        glassTop = 0xD1131E34.toInt(),
        glassBottom = 0xC40B1324.toInt(),
        cardTop = 0xA6213049.toInt(),
        cardBottom = 0x8C152033.toInt(),
        rimHighlight = 0x5CFFFFFF,
        sheen = 0x16FFFFFF
    )

    val THEMES = arrayOf(FROST_CRYSTAL, AURORA_VIOLET, JADE_MIST, OBSIDIAN_GLASS)

    fun get(index: Int): M3Palette {
        return THEMES[index.coerceIn(0, THEMES.lastIndex)]
    }

    fun blend(c1: Int, c2: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val a1 = (c1 ushr 24) and 0xFF
        val r1 = (c1 ushr 16) and 0xFF
        val g1 = (c1 ushr 8) and 0xFF
        val b1 = c1 and 0xFF

        val a2 = (c2 ushr 24) and 0xFF
        val r2 = (c2 ushr 16) and 0xFF
        val g2 = (c2 ushr 8) and 0xFF
        val b2 = c2 and 0xFF

        val a = (a1 + (a2 - a1) * t).toInt() and 0xFF
        val r = (r1 + (r2 - r1) * t).toInt() and 0xFF
        val g = (g1 + (g2 - g1) * t).toInt() and 0xFF
        val b = (b1 + (b2 - b1) * t).toInt() and 0xFF
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(color: Int, alpha: Int): Int {
        return (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
    }
}
