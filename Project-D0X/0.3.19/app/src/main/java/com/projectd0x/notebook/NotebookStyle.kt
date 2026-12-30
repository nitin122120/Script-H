package com.projectd0x.notebook

import android.graphics.Typeface
import android.graphics.Paint
import android.text.style.LineHeightSpan
import java.util.Locale

/**
 * Categorise common desktop DOCX font families for diagnostics. The imported
 * family remains source metadata; final output typefaces are selected explicitly
 * through NotebookFontConfig so DOCX defaults cannot silently replace handwriting.
 */
internal fun resolveDocxFontFamilyName(requestedFamily: String): String {
    val normalized = requestedFamily.trim().lowercase(Locale.ROOT)
    if (normalized == "serif" || normalized == "sans-serif" ||
        normalized == "monospace" || normalized == "sans-serif-condensed"
    ) return normalized

    val compact = normalized.filter { it.isLetterOrDigit() }
    return when {
        compact.startsWith("courier") || compact.startsWith("consolas") ||
            compact.startsWith("cascadiacode") || compact.startsWith("lucidaconsole") ||
            compact == "monaco" -> "monospace"
        compact.startsWith("timesnewroman") || compact.startsWith("georgia") ||
            compact.startsWith("cambria") || compact.startsWith("garamond") ||
            compact.startsWith("palatino") || compact.startsWith("bookantiqua") ||
            compact.startsWith("baskerville") || compact.startsWith("notoserif") -> "serif"
        compact.startsWith("aptos") || compact.startsWith("arial") ||
            compact.startsWith("calibri") || compact.startsWith("corbel") ||
            compact.startsWith("tahoma") || compact.startsWith("verdana") ||
            compact.startsWith("helvetica") || compact.startsWith("notosans") ||
            compact.startsWith("segoe") -> "sans-serif"
        else -> "sans-serif"
    }
}

internal fun resolveDefaultInkColor(backgroundArgb: Int): Int {
    fun linear(channel: Int): Double {
        val value = channel / 255.0
        return if (value <= 0.04045) value / 12.92
        else Math.pow((value + 0.055) / 1.055, 2.4)
    }
    val red = (backgroundArgb shr 16) and 0xFF
    val green = (backgroundArgb shr 8) and 0xFF
    val blue = backgroundArgb and 0xFF
    val luminance = 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    val blackContrast = (luminance + 0.05) / 0.05
    val whiteContrast = 1.05 / (luminance + 0.05)
    return if (whiteContrast > blackContrast) 0xFFFFFFFF.toInt() else 0xFF232B36.toInt()
}

data class DocumentSpacingProfile(
    val dominantBodyFontSizePt: Float,
    val devanagariCharacterShare: Float,
    val ruledSpacingMm: Float,
    val dotGridSpacingMm: Float
)

/**
 * Character-weighted body typography profile. Heading/title/subtitle sizes are
 * excluded so a few large headings do not dictate the paper spacing.
 */
internal fun calculateDocumentSpacingProfile(document: NotebookDocument): DocumentSpacingProfile {
    val weights = linkedMapOf<Float, Int>()
    var bodyCharacters = 0
    var devanagariCharacters = 0

    fun addBodyText(text: String, formats: List<TextFormatRange>, defaultFontPt: Float = 9.12f) {
        if (text.isEmpty()) return
        bodyCharacters += text.length
        devanagariCharacters += findDevanagariRanges(text).sumOf { it.endExclusive - it.start }
        val explicit = formats.filter { it.fontSizePt != null && it.fontSizePt.isFinite() && it.fontSizePt!! > 0f }
        val explicitCharacters = explicit.sumOf { (it.endExclusive - it.start).coerceAtLeast(0) }
        explicit.forEach { range ->
            val size = (range.fontSizePt ?: defaultFontPt).coerceIn(6f, 48f)
            val length = (range.endExclusive - range.start).coerceAtLeast(0)
            weights[size] = (weights[size] ?: 0) + length
        }
        val implicitCharacters = (text.length - explicitCharacters).coerceAtLeast(0)
        if (implicitCharacters > 0) {
            weights[defaultFontPt] = (weights[defaultFontPt] ?: 0) + implicitCharacters
        }
    }

    document.blocks.forEach { block ->
        when (block) {
            is ParagraphBlock -> if (block.role == ParagraphRole.BODY ||
                block.role == ParagraphRole.BULLET || block.role == ParagraphRole.NUMBERED
            ) addBodyText(block.text, block.formats)
            is TableBlock -> block.rows.forEachIndexed { rowIndex, row ->
                row.forEachIndexed { columnIndex, text ->
                    addBodyText(text, block.cellStyles[rowIndex to columnIndex]?.formats.orEmpty())
                }
            }
            else -> Unit
        }
    }

    val dominant = weights.maxByOrNull { it.value }?.key ?: 9.12f
    val devaShare = if (bodyCharacters == 0) 0f
        else (devanagariCharacters.toFloat() / bodyCharacters).coerceIn(0f, 1f)

    // Baseline pitch starts at roughly 1.5x nominal point size and rounds to
    // 0.5 mm. Hindi-heavy content receives additional clearance for matras,
    // reph and lower vowel signs. This is a paper-guide pitch, not font size.
    val ruled = roundToHalfMm((dominant * 0.5f + 1f + if (devaShare >= 0.10f) 0.5f else 0f))
        .coerceIn(5f, 14f)
    // Dot spacing is a visual grid pitch, not a text baseline interval.
    val dots = roundToHalfMm(dominant * 0.30f + 1.5f + if (devaShare >= 0.10f) 0.25f else 0f)
        .coerceIn(3f, 10f)
    return DocumentSpacingProfile(dominant, devaShare, ruled, dots)
}

private fun roundToHalfMm(value: Float): Float = kotlin.math.round(value * 2f) / 2f

internal fun effectiveNotebookPageStyle(
    style: NotebookPageStyle,
    document: NotebookDocument?
): NotebookPageStyle {
    if (!style.autoSpacingEnabled || document == null || style.template == NotebookPageTemplate.PLAIN) return style
    val profile = calculateDocumentSpacingProfile(document)
    return style.copy(
        ruledLineSpacingMm = profile.ruledSpacingMm,
        dotGridSpacingMm = profile.dotGridSpacingMm
    )
}

/**
 * Ruled guides define writing baselines. Dot-grid pitch is a visual placement
 * lattice only; it must not force paragraph lines to occupy multiple dot rows.
 */
internal fun paragraphLineGuidePitchForTemplate(
    template: NotebookPageTemplate,
    ruledPitchPx: Int
): Int? = when (template) {
    NotebookPageTemplate.RULED -> ruledPitchPx.also { require(it > 0) }
    NotebookPageTemplate.PLAIN, NotebookPageTemplate.DOT_GRID -> null
}

internal fun guidePitchForTemplate(template: NotebookPageTemplate, ruledPitchPx: Int, dotPitchPx: Int): Int? =
    when (template) {
        NotebookPageTemplate.PLAIN -> null
        NotebookPageTemplate.RULED -> ruledPitchPx.also { require(it > 0) }
        NotebookPageTemplate.DOT_GRID -> dotPitchPx.also { require(it > 0) }
    }

/**
 * Expands each shaped ruled-paper text line to whole horizontal-guide
 * intervals without changing glyph metrics. Dot-grid and plain templates do
 * not use this span. Extra leading is split above and below the line so
 * Android's single native baseline is centred within its ruled writing band.
 */
internal class NotebookGuideLineHeightSpan(
    private val guidePitchPx: Int
) : LineHeightSpan {
    init {
        require(guidePitchPx > 0) { "Guide pitch must be positive." }
    }

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        v: Int,
        fm: Paint.FontMetricsInt
    ) {
        val naturalHeight = (fm.descent - fm.ascent).coerceAtLeast(1)
        val intervals = ((naturalHeight + guidePitchPx - 1) / guidePitchPx).coerceAtLeast(1)
        val targetHeight = intervals * guidePitchPx
        val extraLeading = targetHeight - naturalHeight
        if (extraLeading <= 0) return

        val leadingAbove = extraLeading / 2
        val leadingBelow = extraLeading - leadingAbove
        fm.ascent -= leadingAbove
        fm.descent += leadingBelow
        fm.top = minOf(fm.top - leadingAbove, fm.ascent)
        fm.bottom = maxOf(fm.bottom + leadingBelow, fm.descent)
    }
}

internal fun calculateLineAdvancePx(lineHeightPx: Int, guidePitchPx: Int?): Int {
    require(lineHeightPx > 0) { "Line height must be positive." }
    if (guidePitchPx == null) return lineHeightPx
    require(guidePitchPx > 0) { "Guide pitch must be positive." }
    val intervals = ((lineHeightPx + guidePitchPx - 1) / guidePitchPx).coerceAtLeast(1)
    return intervals * guidePitchPx
}

internal fun calculateNaturalBaselineY(rowTopY: Float, lineTop: Float, lineBaseline: Float): Float =
    rowTopY + (lineBaseline - lineTop)

/** One baseline for the complete Latin line, based on the union of font metrics. */
internal fun calculateLatinLineBaseline(
    upperGuideY: Float,
    lowerGuideY: Float,
    lineAscent: Float,
    lineDescent: Float
): Float {
    require(lowerGuideY > upperGuideY) { "Lower guide must follow upper guide." }
    require(lineAscent <= lineDescent) { "Invalid font metric envelope." }
    val guideCentre = (upperGuideY + lowerGuideY) / 2f
    return guideCentre - (lineAscent + lineDescent) / 2f
}

enum class ScriptBaselineMode {
    DEVANAGARI_HEADLINE,
    LATIN_CENTERED
}

internal fun calculateDesiredBaselineY(
    mode: ScriptBaselineMode,
    upperGuideY: Float,
    lowerGuideY: Float,
    glyphTopOffset: Float,
    glyphBottomOffset: Float,
    shirorekhaOffset: Float = 0f
): Float = when (mode) {
    ScriptBaselineMode.DEVANAGARI_HEADLINE -> upperGuideY - shirorekhaOffset
    ScriptBaselineMode.LATIN_CENTERED ->
        (upperGuideY + lowerGuideY) / 2f - (glyphTopOffset + glyphBottomOffset) / 2f
}

internal fun migrateNotebookPageTemplate(savedName: String?): NotebookPageTemplate {
    val migratedName = when (savedName) {
        "SQUARE", "GRAPH", null -> "RULED"
        else -> savedName
    }
    return runCatching { NotebookPageTemplate.valueOf(migratedName) }
        .getOrDefault(NotebookPageTemplate.RULED)
}

internal fun snapToGridPx(valuePx: Int, originPx: Int, gridSpacingPx: Int): Int {
    require(gridSpacingPx > 0) { "Grid spacing must be positive." }
    val units = kotlin.math.round((valuePx - originPx).toDouble() / gridSpacingPx).toInt()
    return originPx + units * gridSpacingPx
}

internal fun snapUpToGridPx(valuePx: Int, originPx: Int, gridSpacingPx: Int): Int {
    require(gridSpacingPx > 0) { "Grid spacing must be positive." }
    val delta = (valuePx - originPx).coerceAtLeast(0)
    val units = (delta + gridSpacingPx - 1) / gridSpacingPx
    return originPx + units * gridSpacingPx
}

internal fun calculateGridColumnWidthsPx(
    availableWidthPx: Int,
    columnCount: Int,
    gridSpacingPx: Int
): List<Int> {
    require(availableWidthPx > 0) { "Available width must be positive." }
    require(columnCount > 0) { "Column count must be positive." }
    require(gridSpacingPx > 0) { "Grid spacing must be positive." }
    val units = availableWidthPx / gridSpacingPx
    require(units >= columnCount) { "Not enough grid columns for this table." }
    val baseUnits = units / columnCount
    val remainder = units % columnCount
    return List(columnCount) { index ->
        (baseUnits + if (index < remainder) 1 else 0) * gridSpacingPx
    }
}

/**
 * Page designs supported by the notebook renderer.
 *
 * RULED uses horizontal guides, PLAIN removes visible guides while preserving
 * the writing pitch, and DOT_GRID uses a shared row/column positioning lattice.
 */
enum class NotebookPageTemplate {
    RULED,
    PLAIN,
    DOT_GRID
}

/**
 * Reusable page appearance and geometry. Colours are ARGB integers.
 *
 * Dimensions are millimetres so that the same presets map predictably to the
 * renderer's A4/300-DPI canvas.
 */
data class NotebookPageStyle(
    val template: NotebookPageTemplate = NotebookPageTemplate.RULED,
    val backgroundColor: Int = 0xFFFFFEF9.toInt(),
    val guideColor: Int = 0xFFB1CADE.toInt(),
    val majorGuideColor: Int = 0xFF8FAFC8.toInt(),
    val marginColor: Int = 0xFFDA8E8E.toInt(),
    val guideThicknessPx: Float = 2.2f,
    val majorGuideThicknessPx: Float = 3.0f,
    val marginThicknessPx: Float = 2.4f,
    val textLineSpacingMm: Float = 8f,
    val autoSpacingEnabled: Boolean = true,
    val ruledLineSpacingMm: Float = 8f,
    val dotGridSpacingMm: Float = 5f,
    val dotRadiusPx: Float = 1.8f,
    val leftMarginMm: Float = 22f,
    val topMarginMm: Float = 25f,
    val rightMarginMm: Float = 22f,
    val bottomMarginMm: Float = 22f,
    val showMarginLine: Boolean = true
) {
    init {
        require(guideThicknessPx.isFinite() && guideThicknessPx > 0f)
        require(majorGuideThicknessPx.isFinite() && majorGuideThicknessPx > 0f)
        require(marginThicknessPx.isFinite() && marginThicknessPx > 0f)
        require(dotRadiusPx.isFinite() && dotRadiusPx > 0f)
        require(textLineSpacingMm.isFinite() && textLineSpacingMm >= 3f)
        require(ruledLineSpacingMm.isFinite() && ruledLineSpacingMm >= 2f)
        require(dotGridSpacingMm.isFinite() && dotGridSpacingMm >= 1f)
        require(leftMarginMm.isFinite() && leftMarginMm >= 5f)
        require(rightMarginMm.isFinite() && rightMarginMm >= 5f)
        require(topMarginMm.isFinite() && topMarginMm >= 5f)
        require(bottomMarginMm.isFinite() && bottomMarginMm >= 5f)
        require(leftMarginMm + rightMarginMm < 160f) { "Page margins leave no printable width." }
        require(topMarginMm + bottomMarginMm < 230f) { "Page margins leave no printable height." }
    }

    companion object {
        fun ruled(): NotebookPageStyle = NotebookPageStyle()

        fun plain(
            backgroundColor: Int = 0xFFFFFEF9.toInt(),
            marginColor: Int = 0xFFDA8E8E.toInt()
        ) = NotebookPageStyle(
            template = NotebookPageTemplate.PLAIN,
            backgroundColor = backgroundColor,
            marginColor = marginColor,
            showMarginLine = false
        )

        fun dotGrid(
            backgroundColor: Int = 0xFFFFFEF9.toInt(),
            guideColor: Int = 0xFF8FAFC8.toInt()
        ) = NotebookPageStyle(
            template = NotebookPageTemplate.DOT_GRID,
            backgroundColor = backgroundColor,
            guideColor = guideColor,
            showMarginLine = false
        )
    }
}

/**
 * Authoritative output typefaces for notebook rendering. A full Devanagari run
 * is shaped with devanagariTypeface; Latin runs use latinTypeface. Source DOCX
 * font-family metadata does not override these user-selected output faces.
 */
data class NotebookFontConfig(
    val latinTypeface: Typeface,
    val devanagariTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL),
    val devanagariLocaleTag: String = "hi-IN"
) {
    init {
        require(devanagariLocaleTag.isNotBlank())
    }

    companion object {
        fun withKalamForLatin(kalamTypeface: Typeface) =
            NotebookFontConfig(
                latinTypeface = kalamTypeface,
                devanagariTypeface = Typeface.create("sans-serif", Typeface.NORMAL),
                devanagariLocaleTag = "hi-IN"
            )

        fun withKalamForBothScripts(kalamTypeface: Typeface) =
            NotebookFontConfig(
                latinTypeface = kalamTypeface,
                devanagariTypeface = kalamTypeface,
                devanagariLocaleTag = "hi-IN"
            )
    }
}

/** Resolve the user's Hindi font selection identically for preview, save and restore. */
internal fun resolveHindiTypefaceChoice(choice: String, kalamTypeface: Typeface): Typeface = when (choice) {
    "Kalam handwriting" -> kalamTypeface
    "System serif" -> Typeface.create("serif", Typeface.NORMAL)
    "Monospace" -> Typeface.create("monospace", Typeface.NORMAL)
    "System sans serif" -> Typeface.create("sans-serif", Typeface.NORMAL)
    else -> Typeface.create("sans-serif", Typeface.NORMAL)
}
