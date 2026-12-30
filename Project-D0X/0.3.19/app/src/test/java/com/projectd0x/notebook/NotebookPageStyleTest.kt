package com.projectd0x.notebook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookPageStyleTest {
    @Test
    fun defaultStylePreservesExistingRuledPaperAppearance() {
        val style = NotebookPageStyle.ruled()
        assertEquals(NotebookPageTemplate.RULED, style.template)
        assertEquals(0xFFFFFEF9.toInt(), style.backgroundColor)
        assertEquals(0xFFB1CADE.toInt(), style.guideColor)
        assertEquals(8f, style.ruledLineSpacingMm)
        assertTrue(style.showMarginLine)
    }

    @Test
    fun onlyRuledPlainAndDotGridTemplatesRemain() {
        assertEquals(
            listOf(NotebookPageTemplate.RULED, NotebookPageTemplate.PLAIN, NotebookPageTemplate.DOT_GRID),
            NotebookPageTemplate.values().toList()
        )
        assertEquals(NotebookPageTemplate.PLAIN, NotebookPageStyle.plain().template)
        assertEquals(NotebookPageTemplate.DOT_GRID, NotebookPageStyle.dotGrid().template)
        assertEquals(NotebookPageTemplate.RULED, NotebookPageStyle.ruled().template)
    }

    @Test
    fun pageColoursAndDotDimensionsAreConfigurable() {
        val style = NotebookPageStyle.dotGrid(
            backgroundColor = 0xFF101820.toInt(),
            guideColor = 0xFF405060.toInt()
        ).copy(
            leftMarginMm = 18f,
            rightMarginMm = 16f,
            topMarginMm = 20f,
            bottomMarginMm = 18f,
            dotGridSpacingMm = 5.5f
        )
        assertEquals(0xFF101820.toInt(), style.backgroundColor)
        assertEquals(0xFF405060.toInt(), style.guideColor)
        assertEquals(5.5f, style.dotGridSpacingMm)
    }

    @Test
    fun plainHasNoGuidePitchWhileRuledAndDotGridDo() {
        assertEquals(null, guidePitchForTemplate(NotebookPageTemplate.PLAIN, 94, 59))
        assertEquals(94, guidePitchForTemplate(NotebookPageTemplate.RULED, 94, 59))
        assertEquals(59, guidePitchForTemplate(NotebookPageTemplate.DOT_GRID, 94, 59))
    }

    @Test
    fun plainLineAdvanceUsesNaturalLineHeightWithoutGridRounding() {
        assertEquals(137, calculateLineAdvancePx(137, null))
        assertEquals(94, calculateLineAdvancePx(60, 94))
        assertEquals(188, calculateLineAdvancePx(95, 94))
    }

    @Test
    fun plainBaselinePreservesStaticLayoutLineMetrics() {
        assertEquals(126f, calculateNaturalBaselineY(100f, 0f, 26f))
        assertEquals(148f, calculateNaturalBaselineY(100f, 8f, 56f))
    }

    @Test
    fun baselineRulesPositionTheThreeNormalTextCasesAndLegacyTables() {
        assertEquals(130f, calculateDesiredBaselineY(
            ScriptBaselineMode.DEVANAGARI_HEADLINE, 100f, 194f, -24f, 6f, -30f
        ))
        assertEquals(157f, calculateDesiredBaselineY(
            ScriptBaselineMode.LATIN_CENTERED, 100f, 194f, -25f, 5f
        ))
        assertEquals(157f, calculateLatinLineBaseline(100f, 194f, -25f, 5f))
        assertEquals(156f, calculateLatinLineBaseline(100f, 194f, -30f, 12f))
    }

    @Test
    fun scriptSegmentsKeepHindiWordsWholeOnMixedLines() {
        val mixed = "हिन्दी English पाठ"
        val segments = classifyLineScriptSegments(mixed)
        assertEquals(
            listOf(RenderScript.DEVANAGARI, RenderScript.LATIN, RenderScript.DEVANAGARI),
            segments.map { it.script }
        )
        assertEquals("हिन्दी ", mixed.substring(segments[0].start, segments[0].endExclusive))
        assertEquals("English ", mixed.substring(segments[1].start, segments[1].endExclusive))
        assertEquals("पाठ", mixed.substring(segments[2].start, segments[2].endExclusive))
        assertEquals(listOf(RenderScript.DEVANAGARI), classifyLineScriptSegments("क्षत्रिय").map { it.script })
        assertEquals(listOf(RenderScript.DEVANAGARI), classifyLineScriptSegments("हिन्दी,").map { it.script })
        assertEquals(listOf(RenderScript.DEVANAGARI), classifyLineScriptSegments("हिन्दी—").map { it.script })
        val punctuated = "हिन्दी, English!"
        val punctuatedRuns = classifyLineScriptSegments(punctuated)
        assertEquals("हिन्दी, ", punctuated.substring(punctuatedRuns[0].start, punctuatedRuns[0].endExclusive))
        assertEquals("English!", punctuated.substring(punctuatedRuns[1].start, punctuatedRuns[1].endExclusive))
        assertEquals(listOf(RenderScript.LATIN), classifyLineScriptSegments("English 123").map { it.script })
    }

    @Test
    fun docxDesktopFontsResolveToDeterministicAndroidFamilies() {
        assertEquals("sans-serif", resolveDocxFontFamilyName("Aptos"))
        assertEquals("sans-serif", resolveDocxFontFamilyName("Arial"))
        assertEquals("serif", resolveDocxFontFamilyName("Times New Roman"))
        assertEquals("serif", resolveDocxFontFamilyName("Georgia"))
        assertEquals("monospace", resolveDocxFontFamilyName("Courier New"))
        assertEquals("monospace", resolveDocxFontFamilyName("Consolas"))
        assertEquals("sans-serif", resolveDocxFontFamilyName("Unknown Desktop Font"))
    }

    @Test
    fun oldSquareAndGraphPreferencesMigrateToRuled() {
        assertEquals(NotebookPageTemplate.RULED, migrateNotebookPageTemplate("SQUARE"))
        assertEquals(NotebookPageTemplate.RULED, migrateNotebookPageTemplate("GRAPH"))
        assertEquals(NotebookPageTemplate.DOT_GRID, migrateNotebookPageTemplate("DOT_GRID"))
        assertEquals(NotebookPageTemplate.RULED, migrateNotebookPageTemplate("unknown"))
    }

    @Test
    fun dotGridSnappingUsesOneOriginAndPitch() {
        assertEquals(130, snapToGridPx(127, 100, 10))
        assertEquals(120, snapToGridPx(124, 100, 10))
        assertEquals(130, snapUpToGridPx(127, 100, 10))
        assertEquals(130, snapUpToGridPx(121, 100, 10))
    }

    @Test
    fun dotGridTableStartAlwaysSnapsForwardFromPreviousContent() {
        val paragraphBottom = 435
        val gridOrigin = 295
        val gridPitch = 53
        val tableTop = snapUpToGridPx(paragraphBottom, gridOrigin, gridPitch)
        assertEquals(454, tableTop)
        assertTrue("A dot-grid table must never overlap the preceding paragraph", tableTop >= paragraphBottom)
        assertEquals("An already aligned table start should remain unchanged", 401,
            snapUpToGridPx(401, gridOrigin, gridPitch))
    }

    @Test
    fun tableColumnWidthsUseWholeDotGridIntervals() {
        val widths = calculateGridColumnWidthsPx(113, 3, 10)
        assertEquals(listOf(40, 40, 30), widths)
        assertEquals(110, widths.sum())
        var edge = 50
        widths.forEach {
            edge += it
            assertEquals(0, (edge - 50) % 10)
        }
    }

    @Test
    fun plainAndDotTemplatesCanHideTheMarginRule() {
        assertFalse(NotebookPageStyle.plain().showMarginLine)
        assertFalse(NotebookPageStyle.dotGrid().showMarginLine)
    }

    @Test
    fun dominantBodyFontSizeIsWeightedByCharactersAndIgnoresHeadings() {
        val bodyText = "This is the ordinary body text with much more content than the heading."
        val body = ParagraphBlock(
            text = bodyText,
            role = ParagraphRole.BODY,
            formats = listOf(TextFormatRange(0, bodyText.length, fontSizePt = 12f))
        )
        val heading = ParagraphBlock(
            text = "A very large heading",
            role = ParagraphRole.HEADING,
            formats = listOf(TextFormatRange(0, 21, fontSizePt = 32f))
        )
        val profile = calculateDocumentSpacingProfile(
            NotebookDocument(listOf(heading, body), heading.text.length + body.text.length)
        )
        assertEquals(12f, profile.dominantBodyFontSizePt, 0.001f)
    }

    @Test
    fun devanagariShareAddsVerticalClearanceToAutomaticSpacing() {
        val latin = ParagraphBlock("This is an English paragraph with ordinary body text.")
        val mixed = ParagraphBlock("भारत और English के मिश्रित पाठ का परीक्षण")
        val latinProfile = calculateDocumentSpacingProfile(NotebookDocument(listOf(latin), latin.text.length))
        val mixedProfile = calculateDocumentSpacingProfile(NotebookDocument(listOf(mixed), mixed.text.length))
        assertEquals(0f, latinProfile.devanagariCharacterShare, 0.0001f)
        assertTrue(mixedProfile.devanagariCharacterShare > 0.10f)
        assertTrue(mixedProfile.ruledSpacingMm >= latinProfile.ruledSpacingMm)
    }

    @Test
    fun automaticSpacingChangesRuledAndDotPitchButManualValuesArePreserved() {
        val document = NotebookDocument(
            listOf(ParagraphBlock(
                "A long document body.",
                formats = listOf(TextFormatRange(0, 21, fontSizePt = 16f))
            )),
            21
        )
        val automatic = effectiveNotebookPageStyle(NotebookPageStyle.ruled(), document)
        assertEquals(9f, automatic.ruledLineSpacingMm, 0.001f)
        assertTrue(automatic.dotGridSpacingMm > 5f)

        val manualStyle = NotebookPageStyle.ruled().copy(
            autoSpacingEnabled = false,
            ruledLineSpacingMm = 8.5f,
            dotGridSpacingMm = 6.5f
        )
        val manual = effectiveNotebookPageStyle(manualStyle, document)
        assertEquals(8.5f, manual.ruledLineSpacingMm, 0.001f)
        assertEquals(6.5f, manual.dotGridSpacingMm, 0.001f)
    }

    @Test
    fun printSettingsCalculatePaperGeometryForOrientationAndResolution() {
        val portrait = NotebookPrintSettings(NotebookPaperSize.A4, NotebookOrientation.PORTRAIT, 300)
        val landscape = NotebookPrintSettings(NotebookPaperSize.A4, NotebookOrientation.LANDSCAPE, 150)
        assertEquals(210f, portrait.pageWidthMm, 0.001f)
        assertEquals(297f, portrait.pageHeightMm, 0.001f)
        assertEquals(297f, landscape.pageWidthMm, 0.001f)
        assertEquals(210f, landscape.pageHeightMm, 0.001f)
        assertEquals(3508, portrait.pixelHeight())
        assertEquals(1754, landscape.pixelWidth())
    }

    @Test
    fun pageRangeSupportsListsAndRangesAndRejectsInvalidSyntax() {
        assertTrue(isPageIncludedInRange(1, "1-3,5"))
        assertTrue(isPageIncludedInRange(3, "1-3,5"))
        assertTrue(isPageIncludedInRange(5, "1-3,5"))
        assertFalse(isPageIncludedInRange(4, "1-3,5"))
        assertTrue(isPageIncludedInRange(50, ""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pageRangeRejectsDescendingIntervals() {
        isPageIncludedInRange(1, "5-2")
    }

    @Test(expected = IllegalArgumentException::class)
    fun pageRangeValidatesEveryTokenEvenWhenFirstPageMatches() {
        isPageIncludedInRange(1, "1,invalid")
    }

    @Test
    fun tableCellPaddingIsAConstantPhysicalInsetNotTheDotGridPitch() {
        assertEquals(9, calculateTableCellPaddingPx(150, 100))
        assertEquals(18, calculateTableCellPaddingPx(300, 100))
        assertEquals(35, calculateTableCellPaddingPx(600, 100))
        assertEquals(44, calculateTableCellPaddingPx(600, 125))
    }

    @Test
    fun a4DefaultPrintSettingsPreserveExisting300DpiPageGeometry() {
        val settings = NotebookPrintSettings()
        assertEquals(2480, settings.pixelWidth())
        assertEquals(3508, settings.pixelHeight())
        assertEquals(595, settings.pdfWidthPoints)
        assertEquals(842, settings.pdfHeightPoints)
    }

    @Test
    fun dotGridPitchDoesNotForceParagraphBaselineIntervals() {
        assertNull(paragraphLineGuidePitchForTemplate(NotebookPageTemplate.DOT_GRID, 180))
        assertNull(paragraphLineGuidePitchForTemplate(NotebookPageTemplate.PLAIN, 180))
        assertEquals(180, paragraphLineGuidePitchForTemplate(NotebookPageTemplate.RULED, 180))
    }

    @Test
    fun defaultInkMaintainsContrastOnLightAndDarkPaper() {
        assertEquals(0xFF232B36.toInt(), resolveDefaultInkColor(0xFFFFFEF9.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), resolveDefaultInkColor(0xFF20252B.toInt()))
    }

    @Test
    fun allLatinWordsOnALineShareOneBaselineEvenWithDescenders() {
        val baseline = calculateLatinLineBaseline(100f, 194f, -25f, 5f)
        listOf("cat", "quality", "playing", "jumping", "good", "happy", "psychology")
            .forEach { assertEquals(157f, baseline) }
    }

    @Test
    fun LatinFontMetricsHaveEqualClearanceFromBothGuides() {
        val upper = 200f
        val lower = 294f
        val ascent = -30f
        val descent = 12f
        val baseline = calculateLatinLineBaseline(upper, lower, ascent, descent)
        val topClearance = baseline + ascent - upper
        val bottomClearance = lower - (baseline + descent)
        assertEquals(topClearance, bottomClearance, 0.001f)
    }

    @Test
    fun largeFontLinesReserveWholeGuideIntervals() {
        assertEquals(94, calculateLineAdvancePx(60, 94))
        assertEquals(94, calculateLineAdvancePx(94, 94))
        assertEquals(188, calculateLineAdvancePx(95, 94))
        assertEquals(282, calculateLineAdvancePx(210, 94))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDotSpacingThatWouldCreateAnUnusablePage() {
        NotebookPageStyle(dotGridSpacingMm = 0.25f)
    }
}
