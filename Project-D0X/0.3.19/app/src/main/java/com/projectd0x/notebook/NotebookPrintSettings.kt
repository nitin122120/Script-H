package com.projectd0x.notebook

import kotlin.math.roundToInt

/** Paper formats supported by the notebook PDF exporter. Dimensions are ISO/US millimetres. */
enum class NotebookPaperSize(val widthMm: Float, val heightMm: Float, val label: String) {
    A4(210f, 297f, "A4"),
    A5(148f, 210f, "A5"),
    A3(297f, 420f, "A3"),
    LETTER(215.9f, 279.4f, "Letter"),
    LEGAL(215.9f, 355.6f, "Legal")
}

enum class NotebookOrientation(val label: String) {
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape")
}

/**
 * Print geometry is shared by renderer, live paper preview and PDF serializer.
 * 600 DPI is exposed for supported devices but is intentionally marked high-memory
 * in UI; the renderer uses one page bitmap at a time.
 */
data class NotebookPrintSettings(
    val paperSize: NotebookPaperSize = NotebookPaperSize.A4,
    val orientation: NotebookOrientation = NotebookOrientation.PORTRAIT,
    val dpi: Int = 300,
    val pageRange: String = "",
    val includeNotebookGuides: Boolean = true,
    val includePaperBackground: Boolean = true,
    val showPageNumbers: Boolean = false,
    val contentScalePercent: Int = 100
) {
    init {
        require(dpi in setOf(150, 300, 600)) { "Supported output resolutions are 150, 300 and 600 DPI." }
        require(pageRange.length <= 100) { "Page range is too long." }
        require(contentScalePercent in 50..150) { "Content scale must be between 50% and 150%." }
        parsePageRange(pageRange)
    }

    val pageWidthMm: Float
        get() = if (orientation == NotebookOrientation.PORTRAIT) paperSize.widthMm else paperSize.heightMm

    val pageHeightMm: Float
        get() = if (orientation == NotebookOrientation.PORTRAIT) paperSize.heightMm else paperSize.widthMm

    val pdfWidthPoints: Int
        get() = (pageWidthMm / 25.4f * 72f).roundToInt()

    val pdfHeightPoints: Int
        get() = (pageHeightMm / 25.4f * 72f).roundToInt()

    fun pixelWidth(): Int = (pageWidthMm / 25.4f * dpi).roundToInt()
    fun pixelHeight(): Int = (pageHeightMm / 25.4f * dpi).roundToInt()
}

/**
 * Validates and parses a comma-separated list of 1-based pages/ranges,
 * such as "1-3,5,8-10". Blank means all pages.
 */
internal fun parsePageRange(range: String): List<IntRange> {
    val normalized = range.trim()
    if (normalized.isEmpty()) return emptyList()
    require(normalized.length <= 100) { "Page range is too long." }
    return normalized.split(',').map { token ->
        val part = token.trim()
        require(part.isNotEmpty()) { "Page range contains an empty item." }
        val match = Regex("^(\\d+)(?:-(\\d+))?$").matchEntire(part)
            ?: throw IllegalArgumentException("Invalid page range item: $part")
        val start = match.groupValues[1].toInt()
        val end = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: start
        require(start > 0 && end >= start) { "Invalid page range: $part" }
        start..end
    }
}

/** True when a 1-based source page is selected by the optional range string. */
internal fun isPageIncludedInRange(pageNumber: Int, range: String): Boolean {
    require(pageNumber > 0) { "Page numbers start at 1." }
    val parsed = parsePageRange(range)
    return parsed.isEmpty() || parsed.any { pageNumber in it }
}


/**
 * Table-cell inset is a physical layout metric, not a notebook guide interval.
 * Keep it independent of ruled/dot spacing so changing paper guides cannot
 * multiply table dimensions.
 */
internal fun calculateTableCellPaddingPx(dpi: Int, contentScalePercent: Int): Int {
    require(dpi in setOf(150, 300, 600))
    require(contentScalePercent in 50..150)
    return (1.5f / 25.4f * dpi * contentScalePercent / 100f).roundToInt().coerceAtLeast(1)
}
