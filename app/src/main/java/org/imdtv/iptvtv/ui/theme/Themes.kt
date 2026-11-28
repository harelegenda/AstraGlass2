package org.imdtv.iptvtv.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.settings.ThemeColour
import androidx.compose.ui.graphics.lerp

/** One theme's colours (spec §6A.2). bg = background gradient stops; vod* = Movies/Series screens. */
data class ThemeColors(
    val bg: List<Color>, val panel: Color, val cell: Color, val cellDim: Color, val focus: Color, val onFocus: Color,
    val accent: Color, val text: Color, val muted: Color, val vodBg: Color, val vodCard: Color,
    val outline: Color = Color(0x29FFFFFF),
    val focusBorder: Color = Color.White,
    val cinema: Boolean = false,
    val autumn: Boolean = false,
)

/** How far Theme mode › Dark pulls each gradient stop towards black (still reads as the colour). */
const val DARK_PULL = .75f

/**
 * Celestial Glass's darkest stop is already dark and colours the panels and Settings/Movies backgrounds, so it is pulled
 * less: at .75 they read as plain black on the TV.
 */
private const val DARK_PULL_DEEPEST = .5f

/** One gradient stop of a [ThemeColour], darkened for Theme mode › Dark. */
fun themeStop(argb: Long, dark: Boolean, pull: Float = DARK_PULL): Color = Color(argb).let { if (dark) lerp(it, Color.Black, pull) else it }

fun colorsOf(id: ThemeId, colour: ThemeColour = ThemeColour.DEFAULT, dark: Boolean = false): ThemeColors {
    if (id == ThemeId.ASTRA_AUTUMN) return autumnColors(colour, dark)
    val base = baseColors(id)
    if (colour == ThemeColour.DEFAULT && !dark) return base
    return when (id) {
        ThemeId.ASTRA_CINEMA -> {
            // Tint Cinema's own near-opaque surfaces, keeping its red accent and white focus.
            // DEFAULT is neutral Cinema, not the blue glass gradient. Dark is an extra dimming step.
            fun surface(original: Color, tint: Long): Color {
                val coloured = if (colour == ThemeColour.DEFAULT) original else
                    lerp(original.copy(alpha = 1f), Color(tint), .3f)
                return (if (dark) lerp(coloured, Color.Black, .5f) else coloured)
                    .copy(alpha = original.alpha)
            }
            val (deep, middle, light) = colour.glass
            base.copy(
                bg = base.bg.mapIndexed { i, c -> surface(c, if (i == 0) deep else middle) },
                panel = surface(base.panel, deep), cell = surface(base.cell, middle),
                cellDim = surface(base.cellDim, middle), vodBg = surface(base.vodBg, deep),
                vodCard = surface(base.vodCard, middle), outline = surface(base.outline, light),
            )
        }
        // Celestial Glass: cells, panel and VOD colours follow the chosen gradient the way the default blue's do.
        ThemeId.CELESTIAL_GLASS -> {
            val (d, m, l) = colour.glass.mapIndexed { i, c -> themeStop(c, dark, if (i == 0) DARK_PULL_DEEPEST else DARK_PULL) }
            base.copy(bg = listOf(d, m, l), cell = lerp(l, Color.White, .08f).copy(alpha = .55f), cellDim = l.copy(alpha = .35f),
                panel = lerp(d, Color.Black, .25f).copy(alpha = .94f), onFocus = d, vodBg = lerp(d, Color.Black, .1f), vodCard = lerp(d, m, .35f))
        }
        ThemeId.LIQUID_GLASS -> {
            val bg = colour.liquid.map { themeStop(it, dark) }
            // Dark: the Movies hero fades into vodBg, so the light theme's indigo would show as a bright band; use the
            // middle of the dark backdrop instead.
            if (dark) base.copy(bg = bg, vodBg = lerp(bg[0], bg[1], .5f)) else base.copy(bg = bg)
        }
        else -> base
    }
}

private fun baseColors(id: ThemeId): ThemeColors = when (id) {
    ThemeId.ASTRA_AUTUMN -> autumnColors(ThemeColour.DEFAULT, false)
    ThemeId.ASTRA_CINEMA -> ThemeColors(
        bg = listOf(Color(0xFF0D0D10), Color(0xFF141418)),
        panel = Color(0xF21B1B22), cell = Color(0xE61B1B22), cellDim = Color(0xCC1B1B22),
        focus = Color.White, onFocus = Color(0xFF0D0D10), accent = Color(0xFFE50914),
        text = Color.White, muted = Color(0xCCFFFFFF), vodBg = Color(0xFF0D0D10), vodCard = Color(0xE61B1B22),
        outline = Color(0xFF2D2D37), focusBorder = Color(0xFFE50914), cinema = true,
    )
    // Spec §6A.3: the old blue ~10% darker.
    ThemeId.CELESTIAL_GLASS -> ThemeColors(
        bg = listOf(Color(0xFF0A1753), Color(0xFF1A39A6), Color(0xFF3459CA)),
        panel = Color(0xF0071040), cell = Color(0x8C3F63CF), cellDim = Color(0x59365ABD),
        focus = Color(0xFFEEF3FF), onFocus = Color(0xFF0A1753), accent = Color(0xFFE5A00D),
        text = Color.White, muted = Color(0x9EFFFFFF), vodBg = Color(0xFF0A1440), vodCard = Color(0xFF16245E),
    )
    // Spec §6A.4: light top band, dark grid panel (also the selected tab), yellow focus.
    ThemeId.CELESTIAL_PLUS -> ThemeColors(
        bg = listOf(Color(0xFF2C64D8), Color(0xFF3F7BEA)),
        panel = Color(0xFF1A3696), cell = Color(0xFF2550C8), cellDim = Color(0xFF2F5BD4),
        focus = Color(0xFFF2C94C), onFocus = Color(0xFF0A1A5C), accent = Color(0xFFE5A00D),
        text = Color.White, muted = Color(0xB3FFFFFF), vodBg = Color(0xFF173A9E), vodCard = Color(0xFF2550C8),
    )
    // Spec §6A.5: pale sky, navy number cells, royal-blue name cells, yellow focus.
    ThemeId.CELESTIAL_RETRO -> ThemeColors(
        bg = listOf(Color(0xFFB9D3F2), Color(0xFFE6F0FB)),
        panel = Color(0xFF15257A), cell = Color(0xFF1F3FBF), cellDim = Color(0xFF2546C8),
        focus = Color(0xFFFFCC33), onFocus = Color(0xFF15257A), accent = Color(0xFFE5A00D),
        text = Color.White, muted = Color(0xFF8FA6D9), vodBg = Color(0xFF15257A), vodCard = Color(0xFF1F3FBF),
    )
    // Spec §6A.6: tints over a sharp teal-to-violet backdrop; panels are glass (see Glass.kt).
    ThemeId.LIQUID_GLASS -> ThemeColors(
        bg = listOf(Color(0xFF0FB5BA), Color(0xFF7A3CF0)),
        panel = Color(0x2EFFFFFF), cell = Color(0x26FFFFFF), cellDim = Color(0x1AFFFFFF),
        focus = Color(0xE6FFFFFF), onFocus = Color(0xFF1A1440), accent = Color(0xFFFFB347),
        text = Color.White, muted = Color(0xB3FFFFFF), vodBg = Color(0xFF2A2A6A), vodCard = Color(0x26FFFFFF),
    )
    // Spec §6A.7: green blade, silver side blades (drawn in XcubeFrame), pale-green glossy focus.
    ThemeId.XCUBE_180 -> ThemeColors(
        bg = listOf(Color(0xFF2E8B1E), Color(0xFF5DBB3A), Color(0xFF7BD34A)),
        panel = Color(0xCC1F6A14), cell = Color(0x00000000), cellDim = Color(0x26FFFFFF),
        focus = Color(0xFFE8F5D8), onFocus = Color(0xFF1A3A0E), accent = Color(0xFFE9D58A),
        text = Color.White, muted = Color(0xCCFFFFFF), vodBg = Color(0xFF2E8B1E), vodCard = Color(0x33FFFFFF),
    )
    // Spec §6A.8: deep blue, white text that glows when focused; no cell boxes.
    ThemeId.GAMESTATION -> ThemeColors(
        bg = listOf(Color(0xFF0B2A5A), Color(0xFF0E5C8C)),
        panel = Color(0xF00B2A5A), cell = Color(0x26FFFFFF), cellDim = Color(0x14FFFFFF),
        focus = Color.White, onFocus = Color(0xFF0B2A5A), accent = Color(0xFF99D9FF),
        text = Color.White, muted = Color(0x8CFFFFFF), vodBg = Color(0xFF0B2A5A), vodCard = Color(0x26FFFFFF),
    )
}

data class Theme(val id: ThemeId, val colors: ThemeColors)

fun themeOf(id: ThemeId, colour: ThemeColour = ThemeColour.DEFAULT, dark: Boolean = false) = Theme(id, colorsOf(id, colour, dark))

val LocalTheme = staticCompositionLocalOf { themeOf(ThemeId.ASTRA_CINEMA) }

/** Cinema and the glass themes share Inter; the legacy layouts keep the TV's default font. */
fun usesInter(id: ThemeId) = id == ThemeId.ASTRA_CINEMA || id == ThemeId.CELESTIAL_GLASS || id == ThemeId.LIQUID_GLASS

/** Inter, one variable font file at the weights the app uses. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = androidx.compose.ui.text.font.FontFamily(listOf(400, 500, 600, 700, 800).map { w ->
    androidx.compose.ui.text.font.Font(org.imdtv.iptvtv.R.font.inter, androidx.compose.ui.text.font.FontWeight(w),
        variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w)))
})

/** Opaque surfaces: no glass alpha, keeping text contrast independent of the backdrop. */
val ThemeColors.opaque: Boolean get() = cinema || autumn

private fun autumnColors(colour: ThemeColour, dark: Boolean): ThemeColors {
    val base = if (dark) ThemeColors(
        bg = listOf(Color(0xFF18120F), Color(0xFF251912), Color(0xFF352219)),
        panel = Color(0xFF251C16), cell = Color(0xFF33251B), cellDim = Color(0xFF2B211A),
        vodBg = Color(0xFF18120F), vodCard = Color(0xFF30231B),
        text = Color(0xFFFFF3DC), muted = Color(0xFFDCC5A6), accent = Color(0xFFFFBF47),
        focus = Color(0xFFFFD166), onFocus = Color(0xFF291B13), focusBorder = Color(0xFFFFD166),
        outline = Color(0xFFA27D50), autumn = true,
    ) else ThemeColors(
        bg = listOf(Color(0xFFF6E8CE), Color(0xFFEBD4AA), Color(0xFFDFC18A)),
        panel = Color(0xFFFFF4DF), cell = Color(0xFFF3E1C0), cellDim = Color(0xFFE8D2AC),
        vodBg = Color(0xFFF6E8CE), vodCard = Color(0xFFFFF0D6),
        text = Color(0xFF291B13), muted = Color(0xFF57402B), accent = Color(0xFF8A350F),
        focus = Color(0xFF71300E), onFocus = Color(0xFFFFF5DF), focusBorder = Color(0xFF71300E),
        outline = Color(0xFF8A6840), autumn = true,
    )
    if (colour == ThemeColour.DEFAULT) return base
    val accent = Color(when (colour) {
        ThemeColour.DEFAULT -> if (dark) 0xFFFFBF47 else 0xFF8A350F
        ThemeColour.PURPLE -> if (dark) 0xFFE7A1CC else 0xFF6B2853
        ThemeColour.TEAL -> if (dark) 0xFF78CFC3 else 0xFF185C58
        ThemeColour.GREEN -> if (dark) 0xFFA5CF75 else 0xFF315B26
        ThemeColour.RED -> if (dark) 0xFFFFAD91 else 0xFF8B3028
        ThemeColour.GRAPHITE -> if (dark) 0xFFD5C6B5 else 0xFF49423C
    })
    fun tint(c: Color) = lerp(c, accent, .08f)
    return base.copy(bg = base.bg.map(::tint), panel = tint(base.panel), cell = tint(base.cell),
        cellDim = tint(base.cellDim), vodBg = tint(base.vodBg), vodCard = tint(base.vodCard), accent = accent)
}
