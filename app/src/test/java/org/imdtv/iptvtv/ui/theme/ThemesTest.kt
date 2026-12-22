package org.imdtv.iptvtv.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.settings.ThemeColour
import org.imdtv.iptvtv.data.settings.themeIdOf

class ThemesTest {
    private val originalColours = listOf(ThemeColour.DEFAULT, ThemeColour.PURPLE, ThemeColour.TEAL,
        ThemeColour.GREEN, ThemeColour.RED, ThemeColour.GRAPHITE)

    @Test fun sageIsTheDefaultAndFiveThemesAreOffered() {
        assertEquals(ThemeId.ASTRA_SAGE, org.imdtv.iptvtv.data.settings.AppSettings().theme)
        assertEquals(ThemeId.ASTRA_SAGE, themeIdOf(null))
        assertEquals(ThemeId.ASTRA_CINEMA, themeIdOf("ASTRA_CINEMA"))
        assertEquals(ThemeId.CELESTIAL_GLASS, themeIdOf("CELESTIAL_GLASS"))
        assertEquals(ThemeId.ASTRA_SAGE, themeIdOf("ASTRA_SAGE"))
        assertEquals(listOf(ThemeId.ASTRA_SAGE, ThemeId.ASTRA_OBSIDIAN, ThemeId.CELESTIAL_GLASS, ThemeId.ASTRA_CINEMA, ThemeId.ASTRA_AUTUMN), org.imdtv.iptvtv.data.settings.APPEARANCE_THEMES)
    }

    @Test fun defaultCinemaPaletteIsUnchanged() {
        val expected = ThemeColors(
            bg = listOf(Color(0xFF0D0D10), Color(0xFF141418)),
            panel = Color(0xF21B1B22), cell = Color(0xE61B1B22), cellDim = Color(0xCC1B1B22),
            focus = Color.White, onFocus = Color(0xFF0D0D10), accent = Color(0xFFE50914),
            text = Color.White, muted = Color(0xCCFFFFFF), vodBg = Color(0xFF0D0D10),
            vodCard = Color(0xE61B1B22), outline = Color(0xFF2D2D37),
            focusBorder = Color(0xFFE50914), cinema = true,
        )
        assertEquals(expected, colorsOf(ThemeId.ASTRA_CINEMA))
        assertEquals(expected, colorsOf(ThemeId.ASTRA_CINEMA, ThemeColour.DEFAULT, dark = false))
    }

    @Test fun cinemaColoursAndModeChangeSurfacesAndKeepHighContrast() {
        val base = colorsOf(ThemeId.ASTRA_CINEMA)
        fun contrast(a: Color, b: Color): Float {
            val x = a.luminance(); val y = b.luminance()
            return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
        }
        fun surfaces(c: ThemeColors) = c.bg + listOf(c.panel, c.cell, c.cellDim, c.vodBg, c.vodCard)
        ThemeColour.entries.forEach { colour ->
            val normal = colorsOf(ThemeId.ASTRA_CINEMA, colour)
            val dark = colorsOf(ThemeId.ASTRA_CINEMA, colour, dark = true)
            if (colour != ThemeColour.DEFAULT) {
                surfaces(normal).zip(surfaces(base)).forEach { (actual, original) ->
                    assertTrue("$colour changes Cinema surfaces", actual != original)
                }
            }
            surfaces(dark).zip(surfaces(normal)).forEach { (dimmed, original) ->
                assertTrue("$colour darkens Cinema surfaces", dimmed.luminance() < original.luminance())
            }
            listOf(normal, dark).forEach { c ->
                assertTrue(c.cinema)
                if (colour in originalColours) {
                    assertEquals(base.accent, c.accent)
                    assertEquals(base.focusBorder, c.focusBorder)
                } else {
                    assertTrue(c.accent != base.accent)
                    assertEquals(c.accent, c.focusBorder)
                }
                assertEquals(base.focus, c.focus)
                assertEquals(base.onFocus, c.onFocus)
                assertEquals(base.text, c.text)
                assertEquals(base.muted, c.muted)
                assertEquals(surfaces(base).map { it.alpha }, surfaces(c).map { it.alpha })
                // Check translucent surfaces over each backdrop, including VOD cards over vodBg.
                (c.bg + c.vodBg).forEach { backdrop ->
                    surfaces(c).forEach { surface ->
                        assertTrue("$colour text contrast", contrast(c.text, surface.compositeOver(backdrop)) >= 7f)
                    }
                }
                assertTrue("$colour inverse focus contrast", contrast(c.onFocus, c.focus) >= 7f)
            }
        }
    }

    @Test fun oldNamesReadAsCelestialGlass() {
        listOf("SKY_GLASS", "MIDNIGHT", "PLEZY", "CUSTOM", "nonsense")
            .forEach { assertEquals(it, ThemeId.CELESTIAL_GLASS, themeIdOf(it)) }
    }

    @Test fun liquidGlassNameNowReads() = assertEquals(ThemeId.LIQUID_GLASS, themeIdOf("LIQUID_GLASS"))

    /** The default colour keeps Celestial Glass exactly as it was signed off. */
    @Test fun defaultColourKeepsGlass() = assertEquals(colorsOf(ThemeId.CELESTIAL_GLASS), colorsOf(ThemeId.CELESTIAL_GLASS, ThemeColour.DEFAULT))

    @Test fun colourChangesGlassAndLiquidBackgrounds() {
        ThemeColour.entries.drop(1).forEach { c ->
            assertTrue(c.name, colorsOf(ThemeId.CELESTIAL_GLASS, c).bg != colorsOf(ThemeId.CELESTIAL_GLASS).bg)
            assertTrue(c.name, colorsOf(ThemeId.LIQUID_GLASS, c).bg != colorsOf(ThemeId.LIQUID_GLASS).bg)
        }
    }

    @Test fun colourIgnoredByOtherThemes() = assertEquals(colorsOf(ThemeId.XCUBE_180), colorsOf(ThemeId.XCUBE_180, ThemeColour.RED))

    /** Theme mode › Dark: every colour's background is darker than its light version, in both glass themes. */
    @Test fun darkIsDarkerForEveryColour() {
        fun sum(c: ThemeColors) = c.bg.sumOf { (it.red + it.green + it.blue).toDouble() }
        for (id in listOf(ThemeId.CELESTIAL_GLASS, ThemeId.LIQUID_GLASS)) ThemeColour.entries.forEach { c ->
            assertTrue("$id $c", sum(colorsOf(id, c, dark = true)) < sum(colorsOf(id, c)))
            assertTrue("$id $c", colorsOf(id, c, dark = true).bg.all { it.alpha == 1f })
        }
    }

    /** dark = false is today's output exactly (default argument and explicit false). */
    @Test fun lightIsUnchanged() {
        assertEquals(colorsOf(ThemeId.CELESTIAL_GLASS), colorsOf(ThemeId.CELESTIAL_GLASS, ThemeColour.DEFAULT, dark = false))
        ThemeId.entries.forEach { id -> ThemeColour.entries.forEach { c -> assertEquals("$id $c", colorsOf(id, c), colorsOf(id, c, false)) } }
        assertEquals(androidx.compose.ui.graphics.Color(0xFF0A1753), colorsOf(ThemeId.CELESTIAL_GLASS).bg[0])
    }

    @Test fun darkIgnoredByOtherThemes() = listOf(ThemeId.CELESTIAL_PLUS, ThemeId.CELESTIAL_RETRO, ThemeId.XCUBE_180, ThemeId.GAMESTATION)
        .forEach { assertEquals(it.name, colorsOf(it, ThemeColour.RED), colorsOf(it, ThemeColour.RED, dark = true)) }

    @Test fun everyThemeHasColours() {
        ThemeId.entries.forEach { assertTrue(it.name, colorsOf(it).bg.size >= 2) }
    }

    @Test fun modernThemesUseInter() = assertEquals(
        setOf(ThemeId.ASTRA_CINEMA, ThemeId.CELESTIAL_GLASS, ThemeId.LIQUID_GLASS, ThemeId.ASTRA_AUTUMN, ThemeId.ASTRA_SAGE, ThemeId.ASTRA_OBSIDIAN),
        ThemeId.entries.filter { usesInter(it) }.toSet())

    @Test fun autumnPalettesAndAllColoursKeepReadableOpaqueSurfaces() {
        fun contrast(a: Color, b: Color): Float = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
        for (dark in listOf(false, true)) for (colour in ThemeColour.entries) {
            val c = colorsOf(ThemeId.ASTRA_AUTUMN, colour, dark)
            assertTrue(c.autumn)
            assertTrue(!c.cinema)
            val base = colorsOf(ThemeId.ASTRA_AUTUMN, dark = dark)
            assertEquals(base.text, c.text)
            if (colour != ThemeColour.DEFAULT) {
                assertTrue("$colour changes Autumn focus", c.focus != base.focus)
                assertTrue("$colour changes Autumn focus border", c.focusBorder != base.focusBorder)
            }
            (c.bg + listOf(c.panel, c.cell, c.cellDim, c.vodBg, c.vodCard)).forEach {
                assertEquals(1f, it.alpha)
                assertTrue("$colour $dark primary", contrast(c.text, it) >= 7f)
                assertTrue("$colour $dark secondary", contrast(c.muted, it) >= 4.5f)
            }
            assertTrue(contrast(c.onFocus, c.focus) >= 7f)
            if (colour != ThemeColour.DEFAULT) assertTrue(c.bg != base.bg)
        }
        assertEquals(Color(0xFFF2E9DC), colorsOf(ThemeId.ASTRA_AUTUMN).bg.first())
        assertEquals(Color(0xFF18120F), colorsOf(ThemeId.ASTRA_AUTUMN, dark = true).bg.first())
    }

    @Test fun sagePalettesApplyColoursWithReadableTranslucentSurfaces() {
        fun contrast(a: Color, b: Color): Float =
            (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)

        for (dark in listOf(false, true)) for (colour in ThemeColour.entries) {
            val c = colorsOf(ThemeId.ASTRA_SAGE, colour, dark)
            val base = colorsOf(ThemeId.ASTRA_SAGE, dark = dark)
            assertTrue(c.sage)
            assertTrue(c.contrastAware)
            assertTrue(!c.autumn)
            assertTrue(contrast(c.onFocus, c.focus) >= 7f)
            for (surface in c.bg + listOf(c.panel, c.cell, c.cellDim, c.vodBg, c.vodCard)) {
                for (backdrop in c.bg) {
                    val composite = surface.compositeOver(backdrop)
                    assertTrue("$colour $dark primary", contrast(c.text, composite) >= 7f)
                    assertTrue("$colour $dark secondary", contrast(c.muted, composite) >= 4.5f)
                }
            }
            if (colour != ThemeColour.DEFAULT) {
                assertTrue("$colour changes Sage surfaces", c.bg != base.bg)
                assertTrue("$colour changes Sage focus", c.focus != base.focus)
            }
            assertEquals(if (dark) .8f else 1f, c.panel.alpha, .01f)
        }
        assertEquals(Color(0xFFEDF5F0), colorsOf(ThemeId.ASTRA_SAGE).bg.first())
        assertEquals(Color(0xFF0E1512), colorsOf(ThemeId.ASTRA_SAGE, dark = true).bg.first())
    }

    @Test fun additionalColoursWorkAcrossAllOfferedThemesAndSurviveSwitching() {
        val themes = org.imdtv.iptvtv.data.settings.APPEARANCE_THEMES
        val additional = ThemeColour.entries.filterNot { it in originalColours }
        assertEquals(10, additional.size)
        fun contrast(a: Color, b: Color): Float =
            (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
        for (theme in themes) for (dark in listOf(false, true)) {
            val palettes = additional.map { colorsOf(theme, it, dark) }
            assertEquals("$theme distinct palettes", additional.size, palettes.distinct().size)
            for ((colour, c) in additional.zip(palettes)) {
                assertTrue("$theme $colour changes palette", c != colorsOf(theme, dark = dark))
                assertTrue("$theme $colour focus contrast", contrast(c.onFocus, c.focus) >= 7f)
                if (theme == ThemeId.ASTRA_OBSIDIAN) {
                    val base = colorsOf(theme)
                    assertEquals(base.bg, c.bg)
                    assertEquals(base.panel, c.panel)
                    assertEquals(base.cell, c.cell)
                    assertEquals(base.vodBg, c.vodBg)
                    assertEquals(base.vodCard, c.vodCard)
                }
                val settings = org.imdtv.iptvtv.data.settings.AppSettings(theme = theme,
                    themeColour = colour, themeDark = dark)
                val other = themes.first { it != theme }
                val restored = settings.withTheme(other).withTheme(theme)
                assertEquals(colour, restored.themeColour)
                assertEquals(dark, restored.themeDark)
            }
        }
    }

    @Test fun autumnLookSurvivesThemeSwitchAndResetRestoresSage() {
        val autumn = org.imdtv.iptvtv.data.settings.AppSettings().withTheme(ThemeId.ASTRA_AUTUMN)
            .copy(themeColour = ThemeColour.RED, themeDark = true)
        val restored = autumn.withTheme(ThemeId.ASTRA_CINEMA).withTheme(ThemeId.ASTRA_AUTUMN)
        assertEquals(ThemeColour.RED, restored.themeColour)
        assertTrue(restored.themeDark)
        assertEquals(ThemeId.ASTRA_SAGE, restored.resetAppearance().theme)
        assertEquals(ThemeId.ASTRA_AUTUMN, themeIdOf("ASTRA_AUTUMN"))
    }
}
