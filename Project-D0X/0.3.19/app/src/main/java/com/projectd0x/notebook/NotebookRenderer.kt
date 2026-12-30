package com.projectd0x.notebook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Path
import android.graphics.DashPathEffect
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.style.AlignmentSpan
import android.text.style.LineBackgroundSpan
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.text.style.StrikethroughSpan
import android.text.style.ForegroundColorSpan
import android.text.style.BackgroundColorSpan
import android.text.style.AbsoluteSizeSpan
import android.graphics.Typeface
import android.os.SystemClock
import android.os.Debug
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class ScriptRange(val start: Int, val endExclusive: Int)
private fun isDevanagariCodePoint(codePoint: Int): Boolean =
    codePoint in 0x0900..0x097F ||
        codePoint in 0x1CD0..0x1CFF ||
        codePoint in 0xA8E0..0xA8FF ||
        codePoint in 0x11B00..0x11B09 ||
        codePoint == 0x200C || codePoint == 0x200D

internal fun findDevanagariRanges(text: String): List<ScriptRange> {
    val ranges = ArrayList<ScriptRange>()
    var index = 0
    var rangeStart = -1
    while (index < text.length) {
        val codePoint = Character.codePointAt(text, index)
        val length = Character.charCount(codePoint)
        val isDevanagari = isDevanagariCodePoint(codePoint)
        if (isDevanagari) {
            if (rangeStart < 0) rangeStart = index
        } else if (rangeStart >= 0) {
            ranges.add(ScriptRange(rangeStart, index))
            rangeStart = -1
        }
        index += length
    }
    if (rangeStart >= 0) ranges.add(ScriptRange(rangeStart, text.length))
    return ranges
}



// Retained as a pure diagnostic/test helper. Rendering no longer splits shaped
// lines into script fragments; Android StaticLayout draws every mixed-script
// line in one native pass.
internal enum class RenderScript { DEVANAGARI, LATIN }
internal data class ScriptTextSegment(val start: Int, val endExclusive: Int, val script: RenderScript)

internal fun classifyLineScriptSegments(text: String): List<ScriptTextSegment> {
    if (text.isEmpty()) return emptyList()
    data class Entry(val start: Int, val end: Int, val strong: RenderScript?, val whitespace: Boolean)
    val entries = ArrayList<Entry>()
    var index = 0
    var hasDevanagari = false
    var hasLatin = false
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        val end = index + Character.charCount(cp)
        val script = when {
            isDevanagariCodePoint(cp) -> RenderScript.DEVANAGARI
            Character.isLetterOrDigit(cp) -> RenderScript.LATIN
            else -> null
        }
        if (script == RenderScript.DEVANAGARI) hasDevanagari = true
        if (script == RenderScript.LATIN) hasLatin = true
        entries.add(Entry(index, end, script, Character.isWhitespace(cp) || Character.isSpaceChar(cp)))
        index = end
    }
    if (!hasDevanagari) return listOf(ScriptTextSegment(0, text.length, RenderScript.LATIN))
    if (!hasLatin) return listOf(ScriptTextSegment(0, text.length, RenderScript.DEVANAGARI))

    val assigned = arrayOfNulls<RenderScript>(entries.size)
    entries.forEachIndexed { i, entry -> if (!entry.whitespace) assigned[i] = entry.strong }
    // Neutral punctuation and whitespace remain with the preceding script;
    // leading neutral characters attach to the next script.
    for (i in entries.indices) {
        if (assigned[i] != null) continue
        val previous = (i - 1 downTo 0).firstNotNullOfOrNull { assigned[it] }
        val next = (i + 1 until entries.size).firstNotNullOfOrNull { assigned[it] }
        assigned[i] = previous ?: next
    }

    val result = ArrayList<ScriptTextSegment>()
    var runStart = -1
    var runEnd = -1
    var runScript: RenderScript? = null
    entries.forEachIndexed { i, entry ->
        val current = assigned[i]
        if (current == runScript && runEnd == entry.start) {
            runEnd = entry.end
        } else {
            if (runScript != null) result.add(ScriptTextSegment(runStart, runEnd, runScript))
            runStart = entry.start
            runEnd = entry.end
            runScript = current
        }
    }
    if (runScript != null) result.add(ScriptTextSegment(runStart, runEnd, runScript))
    return result
}


/**
 * Keeps each complete Devanagari word/run on its script-specific face and Hindi locale.
 * Android's OpenType shaping lays out half-forms, reph, matras and the font's
 * continuous shirorekha. Do not split these ranges into per-codepoint spans or
 * draw a synthetic overline: the shaped glyphs own the headline.
 */
private class TypefaceRunSpan(
    private val typeface: Typeface,
    localeTag: String
) : MetricAffectingSpan() {
    private val scriptLocale = Locale.forLanguageTag(localeTag)

    override fun updateMeasureState(textPaint: TextPaint) {
        textPaint.typeface = typeface
        textPaint.textLocale = scriptLocale
    }

    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.typeface = typeface
        textPaint.textLocale = scriptLocale
    }
}

/**
 * Draws OOXML underline styles which Android's built-in UnderlineSpan cannot
 * represent. The span is range-aware and is clipped to each StaticLayout line.
 */
private class DocxUnderlineDecorationSpan(
    private val rangeStart: Int,
    private val rangeEnd: Int,
    private val decorationStyle: String
) : LineBackgroundSpan {
    override fun drawBackground(
        canvas: Canvas,
        paint: Paint,
        left: Int,
        right: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        lineNumber: Int
    ) {
        val segmentStart = maxOf(start, rangeStart)
        val segmentEnd = minOf(end, rangeEnd)
        if (segmentEnd <= segmentStart) return

        val decorationKind = when (decorationStyle.lowercase(Locale.ROOT)) {
            "wavy" -> "wave"
            "heavy" -> "thick"
            "dash", "dashlong" -> "dashed"
            "dotdash", "dotdotdash" -> "dashdot"
            else -> decorationStyle.lowercase(Locale.ROOT)
        }
        // Use the actual run's text metrics and print-DPI-scaled paint. The
        // stroke sits in the lower font-metric band, below glyph descenders,
        // and is intentionally thicker than Android's hairline-like default.
        val thickness = (paint.textSize / 26f).coerceAtLeast(1.5f)
        val descent = paint.fontMetrics.descent.coerceAtLeast(paint.textSize * 0.12f)
        val singleOffset = min(descent * 0.74f, paint.textSize * 0.18f).coerceAtLeast(2f)
        val doubleOffset = min(descent * 0.38f, paint.textSize * 0.10f).coerceAtLeast(1.25f)
        val decorationPaint = Paint(paint).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (decorationKind == "thick") thickness * 1.8f else thickness
            strokeCap = if (decorationKind == "dotted") Paint.Cap.ROUND else Paint.Cap.BUTT
            pathEffect = when (decorationKind) {
                "dotted" -> DashPathEffect(floatArrayOf(thickness, thickness * 2.2f), 0f)
                "dash", "dashed" -> DashPathEffect(floatArrayOf(thickness * 4f, thickness * 2f), 0f)
                "dashdot" -> DashPathEffect(
                    floatArrayOf(thickness * 4f, thickness * 1.5f, thickness, thickness * 1.5f),
                    0f
                )
                else -> null
            }
        }

        fun drawSegment(from: Int, to: Int) {
            if (to <= from) return
            val x1 = left + paint.measureText(text, start, from)
            val x2 = left + paint.measureText(text, start, to)
            if (x2 <= x1) return
            val lineY = baseline + if (decorationKind == "double") doubleOffset else singleOffset
            when (decorationKind) {
                "double" -> {
                    val secondY = lineY + thickness * 1.65f
                    canvas.drawLine(x1, lineY, x2, lineY, decorationPaint)
                    canvas.drawLine(x1, secondY, x2, secondY, decorationPaint)
                }
                "wave" -> {
                    val path = Path()
                    val wavelength = (thickness * 7f).coerceAtLeast(5f)
                    val amplitude = (thickness * 1.4f).coerceAtLeast(1.2f)
                    path.moveTo(x1, lineY)
                    var x = x1
                    var up = true
                    while (x < x2) {
                        val nextX = minOf(x + wavelength / 2f, x2)
                        path.quadTo(
                            (x + nextX) / 2f,
                            lineY + if (up) -amplitude else amplitude,
                            nextX,
                            lineY
                        )
                        up = !up
                        x = nextX
                    }
                    canvas.drawPath(path, decorationPaint)
                }
                else -> canvas.drawLine(x1, lineY, x2, lineY, decorationPaint)
            }
        }

        if (decorationKind == "words") {
            // Word-only underline deliberately skips spaces, matching OOXML
            // w:u val="words" instead of drawing one continuous sentence rule.
            var cursor = segmentStart
            while (cursor < segmentEnd) {
                while (cursor < segmentEnd && text[cursor].isWhitespace()) cursor++
                val wordStart = cursor
                while (cursor < segmentEnd && !text[cursor].isWhitespace()) cursor++
                if (cursor > wordStart) drawSegment(wordStart, cursor)
            }
        } else {
            drawSegment(segmentStart, segmentEnd)
        }
    }
}



object NotebookRenderer {
    private class FirstPagePreviewReady : RuntimeException()
    private const val DPI = 300
    private const val W = 2480
    private const val H = 3508
    private const val MM = DPI / 25.4f

    fun render(
        document: NotebookDocument,
        handwritingTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    ): List<Bitmap> = render(
        document,
        NotebookFontConfig.withKalamForBothScripts(handwritingTypeface),
        NotebookPageStyle.ruled()
    )

    fun render(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        pageStyle: NotebookPageStyle = NotebookPageStyle.ruled(),
        printSettings: NotebookPrintSettings = NotebookPrintSettings()
    ): List<Bitmap> = renderInternal(document, fonts, pageStyle, printSettings, null)

    /**
     * Render only the first page through the production layout engine, returning
     * a downscaled preview bitmap. The full-resolution working page is recycled
     * immediately; the caller owns the small preview image.
     */
    fun renderFirstPagePreview(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        pageStyle: NotebookPageStyle,
        printSettings: NotebookPrintSettings = NotebookPrintSettings(),
        maxPreviewWidthPx: Int = 560
    ): Bitmap {
        require(maxPreviewWidthPx > 0)
        var preview: Bitmap? = null
        try {
            renderInternal(document, fonts, pageStyle, printSettings) { bitmap, pageIndex ->
                if (pageIndex == 1) {
                    val scale = min(1f, maxPreviewWidthPx / bitmap.width.toFloat())
                    val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
                    val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
                    preview = Bitmap.createScaledBitmap(bitmap, width, height, true)
                    throw FirstPagePreviewReady()
                }
            }
        } catch (_: FirstPagePreviewReady) {
            // Intentional early completion: renderInternal releases the
            // full-resolution working page in its dedicated preview branch.
        }
        return preview ?: error("The document did not produce a preview page.")
    }

    /**
     * Renders and delivers each page as soon as it is complete. The callback
     * owns the bitmap only for the duration of the call; it is recycled
     * immediately afterwards. This is the required path for full-document
     * exports so 300-DPI page memory does not accumulate with page count.
     */
    fun renderEachPage(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        pageStyle: NotebookPageStyle = NotebookPageStyle.ruled(),
        printSettings: NotebookPrintSettings = NotebookPrintSettings(),
        onPageRendered: (Bitmap, Int) -> Unit
    ): Int {
        var deliveredPageCount = 0
        renderInternal(document, fonts, pageStyle, printSettings) { pageBitmap, pageIndex ->
            val allocationBytes = pageBitmap.allocationByteCount
            try {
                onPageRendered(pageBitmap, pageIndex)
                deliveredPageCount = pageIndex
            } finally {
                if (!pageBitmap.isRecycled) pageBitmap.recycle()
                D0xDiagnostics.record(
                    "PAGE_BITMAP_RELEASED",
                    "pageIndex" to pageIndex,
                    "allocationByteCount" to allocationBytes,
                    "recycled" to pageBitmap.isRecycled
                )
            }
        }
        return deliveredPageCount
    }

    private fun renderInternal(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        requestedPageStyle: NotebookPageStyle,
        printSettings: NotebookPrintSettings,
        onPageRendered: ((Bitmap, Int) -> Unit)?
    ): List<Bitmap> {
        val renderStartedAtMs = SystemClock.elapsedRealtime()
        val pageStyle = effectiveNotebookPageStyle(requestedPageStyle, document)
        val renderBackgroundColor = if (printSettings.includePaperBackground) {
            pageStyle.backgroundColor
        } else {
            Color.WHITE
        }
        val pageWidth = printSettings.pixelWidth()
        val pageHeight = printSettings.pixelHeight()
        val dpi = printSettings.dpi
        val physicalScaleFactor = printSettings.contentScalePercent / 100f
        val dpiScale = (dpi / DPI.toFloat()) * physicalScaleFactor
        val mmScale = (dpi / 25.4f) * physicalScaleFactor
        fun mm(value: Float): Int = (value * mmScale).toInt()

        val ruledSpacing = mm(pageStyle.ruledLineSpacingMm).coerceAtLeast(1)
        val dotGridSpacing = mm(pageStyle.dotGridSpacingMm).coerceAtLeast(1)
        val guidePitchPx = guidePitchForTemplate(pageStyle.template, ruledSpacing, dotGridSpacing)
        // Only ruled paper couples text baselines to guide intervals. Dot-grid
        // spacing controls the visible lattice and table column alignment, not
        // paragraph line height or table row height.
        val paragraphLineGuidePitchPx =
            paragraphLineGuidePitchForTemplate(pageStyle.template, ruledSpacing)
        val spacingProfile = if (requestedPageStyle.autoSpacingEnabled) calculateDocumentSpacingProfile(document) else null
        // Plain has no virtual guides. This gap is used only after non-text
        // blocks and never participates in text baseline or line-height logic.
        val blockFlowGapPx = guidePitchPx ?: mm(3f).coerceAtLeast(1)
        val left = mm(pageStyle.leftMarginMm)
        val right = mm(pageStyle.rightMarginMm)
        val top = mm(pageStyle.topMarginMm)
        val bottom = pageHeight - mm(pageStyle.bottomMarginMm)
        val contentWidth = pageWidth - left - right
        // The retained list is used only by preview/tests that explicitly call
        // render(). Export callers use renderEachPage() and never accumulate it.
        val pages = ArrayList<Bitmap>()
        var completedPageCount = 0
        var totalPageBitmapBytes = 0L
        var peakPageBitmapBytes = 0L

        fun publishPage(pageBitmap: Bitmap) {
            val pageIndex = completedPageCount + 1
            if (printSettings.showPageNumbers) {
                val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = resolveDefaultInkColor(renderBackgroundColor)
                    textSize = dpi * 12f / 72f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                }
                val footerY = (pageHeight - mm(pageStyle.bottomMarginMm) / 2f)
                    .coerceIn(numberPaint.textSize, pageHeight - 2f)
                Canvas(pageBitmap).drawText(pageIndex.toString(), pageWidth / 2f, footerY, numberPaint)
                D0xDiagnostics.record(
                    "PRINT_PAGE_NUMBER_DRAWN",
                    "pageIndex" to pageIndex,
                    "x" to (pageWidth / 2f),
                    "baselineY" to footerY
                )
            }
            val allocationBytes = pageBitmap.allocationByteCount.toLong()
            totalPageBitmapBytes += allocationBytes
            peakPageBitmapBytes = max(peakPageBitmapBytes, allocationBytes)
            D0xDiagnostics.record(
                "PAGE_FINALIZED",
                "pageIndex" to pageIndex,
                "bitmapAllocationBytes" to allocationBytes,
                "streamed" to (onPageRendered != null)
            )
            if (onPageRendered != null) {
                // renderEachPage owns release; the callback cannot retain a
                // live page bitmap beyond this invocation.
                onPageRendered.invoke(pageBitmap, pageIndex)
            } else {
                pages.add(pageBitmap)
            }
            completedPageCount = pageIndex
        }

        fun makePage(): Pair<Bitmap, Canvas> {
            val pageIndex = completedPageCount + 1
            val bitmapConfig = if (dpi >= 600) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            val bitmap = Bitmap.createBitmap(pageWidth, pageHeight, bitmapConfig)
            val canvas = Canvas(bitmap)
            canvas.drawColor(renderBackgroundColor)

            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pageStyle.guideColor
                strokeWidth = pageStyle.guideThicknessPx * dpiScale
                style = Paint.Style.STROKE
            }
            val majorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pageStyle.majorGuideColor
                strokeWidth = pageStyle.majorGuideThicknessPx * dpiScale
                style = Paint.Style.STROKE
            }
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pageStyle.guideColor
                style = Paint.Style.FILL
            }

            if (printSettings.includeNotebookGuides) {
                when (pageStyle.template) {
                    NotebookPageTemplate.PLAIN -> Unit
                    NotebookPageTemplate.RULED -> {
                        var y = top.toFloat()
                        while (y < bottom) {
                            canvas.drawLine(left.toFloat(), y, (pageWidth - right).toFloat(), y, guidePaint)
                            y += ruledSpacing
                        }
                    }
                    NotebookPageTemplate.DOT_GRID -> {
                        // Grid origin and pitch are shared by text rows and table geometry.
                        var y = top.toFloat()
                        while (y <= bottom) {
                            var x = left.toFloat()
                            while (x <= pageWidth - right) {
                                canvas.drawCircle(x, y, pageStyle.dotRadiusPx * dpiScale, dotPaint)
                                x += dotGridSpacing
                            }
                            y += dotGridSpacing
                        }
                    }
                }
            }

            if (pageStyle.showMarginLine && printSettings.includeNotebookGuides) {
                val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pageStyle.marginColor
                    strokeWidth = pageStyle.marginThicknessPx * dpiScale
                }
                canvas.drawLine(left - mm(2f).toFloat(), top.toFloat(), left - mm(2f).toFloat(), bottom.toFloat(), marginPaint)
            }
            D0xDiagnostics.record(
                "PAGE_CANVAS_CREATED",
                "pageIndex" to pageIndex,
                "widthPx" to pageWidth,
                "heightPx" to pageHeight,
                "dpi" to dpi,
                "bitmapConfig" to bitmapConfig.name,
                "estimatedBitmapBytes" to bitmap.allocationByteCount,
                "highDpiReducedColorDepth" to (bitmapConfig == Bitmap.Config.RGB_565),
                "template" to pageStyle.template.name,
                "backgroundArgb" to pageStyle.backgroundColor,
                "guideArgb" to pageStyle.guideColor,
                "leftMarginPx" to left,
                "rightMarginPx" to right,
                "topMarginPx" to top,
                "bottomMarginPx" to bottom
            )
            return bitmap to canvas
        }

        var pagePair = makePage()
        var bitmap = pagePair.first
        var canvas = pagePair.second
        var cursorY = top.toFloat()
        var pageHasContent = false

        try {
        fun nextPage() {
            D0xDiagnostics.record(
                "PAGE_FINALIZED_LAYOUT",
                "pageIndex" to (completedPageCount + 1),
                "lastContentY" to cursorY,
                "usableTopY" to top,
                "usableBottomY" to bottom,
                "overflowPx" to (cursorY - bottom).coerceAtLeast(0f)
            )
            publishPage(bitmap)
            pagePair = makePage()
            bitmap = pagePair.first
            canvas = pagePair.second
            cursorY = top.toFloat()
            pageHasContent = false
        }

        fun ensureRoom(height: Float) {
            if (cursorY + height > bottom && cursorY > top) nextPage()
        }

        D0xDiagnostics.record(
            "RENDER_START",
            "startedAtElapsedRealtimeMs" to renderStartedAtMs,
            "blockCount" to document.blocks.size,
            "characterCount" to document.characterCount,
            "template" to pageStyle.template.name,
            "fontLatin" to fonts.latinTypeface.toString(),
            "fontDevanagari" to fonts.devanagariTypeface.toString(),
            "locale" to fonts.devanagariLocaleTag,
            "contentWidthPx" to contentWidth,
            "guidePitchPx" to guidePitchPx,
            "ruledSpacingPx" to ruledSpacing,
            "dotGridSpacingPx" to dotGridSpacing,
            "ruledSpacingMmEffective" to pageStyle.ruledLineSpacingMm,
            "dotGridSpacingMmEffective" to pageStyle.dotGridSpacingMm,
            "automaticSpacingEnabled" to requestedPageStyle.autoSpacingEnabled,
            "includePaperBackground" to printSettings.includePaperBackground,
            "renderBackgroundArgb" to renderBackgroundColor,
            "dominantBodyFontSizePt" to spacingProfile?.dominantBodyFontSizePt,
            "devanagariCharacterShare" to spacingProfile?.devanagariCharacterShare,
            "paperSize" to printSettings.paperSize.name,
            "orientation" to printSettings.orientation.name,
            "printDpi" to dpi,
            "contentScalePercent" to printSettings.contentScalePercent
        )

        fun createPaint(role: ParagraphRole, bold: Boolean = false, italic: Boolean = false): TextPaint {
            val size = when (role) {
                ParagraphRole.TITLE -> 46f * dpiScale
                ParagraphRole.HEADING -> 41f * dpiScale
                ParagraphRole.SUBTITLE -> 35f * dpiScale
                else -> 38f * dpiScale
            }
            val isBold = bold || role == ParagraphRole.TITLE || role == ParagraphRole.HEADING
            val isItalic = italic || role == ParagraphRole.SUBTITLE
            val style = when {
                isBold && isItalic -> Typeface.BOLD_ITALIC
                isBold -> Typeface.BOLD
                isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            return TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = resolveDefaultInkColor(renderBackgroundColor)
                textSize = size
                typeface = Typeface.create(fonts.latinTypeface, style)
            }
        }

        fun applyDevanagariTypeface(
            styled: SpannableStringBuilder,
            sourceText: String,
            destinationOffset: Int,
            style: Int
        ) {
            val scriptTypeface = Typeface.create(fonts.devanagariTypeface, style)
            for (range in findDevanagariRanges(sourceText)) {
                val start = range.start + destinationOffset
                val end = range.endExclusive + destinationOffset
                styled.setSpan(
                    TypefaceRunSpan(scriptTypeface, fonts.devanagariLocaleTag),
                    start,
                    end,
                    SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                D0xDiagnostics.record(
                    "DEVANAGARI_SHAPING_RUN_APPLIED",
                    "start" to start,
                    "endExclusive" to end,
                    "locale" to fonts.devanagariLocaleTag,
                    "fontStyle" to style,
                    "shaping" to "single_script_run",
                    "shirorekha" to "font_shaped_word_headline"
                )
            }
        }

                fun applyTextFormats(styled: SpannableStringBuilder, formats: List<TextFormatRange>, destinationOffset: Int) {
            for (format in formats) {
                val start = (format.start + destinationOffset).coerceIn(0, styled.length)
                val end = (format.endExclusive + destinationOffset).coerceIn(start, styled.length)
                if (end <= start) continue
                if (format.bold || format.italic) {
                    val style = when {
                        format.bold && format.italic -> Typeface.BOLD_ITALIC
                        format.bold -> Typeface.BOLD
                        else -> Typeface.ITALIC
                    }
                    styled.setSpan(StyleSpan(style), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (format.underline) {
                    val underlineStyle = format.underlineStyle
                        ?.lowercase(Locale.ROOT)
                        ?.takeIf { it.isNotBlank() && it != "none" }
                        ?: "single"
                    styled.setSpan(
                        DocxUnderlineDecorationSpan(start, end, underlineStyle),
                        start,
                        end,
                        SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    D0xDiagnostics.record(
                        "DOCX_UNDERLINE_STYLE_RENDERED",
                        "style" to underlineStyle,
                        "start" to start,
                        "endExclusive" to end,
                        "renderer" to "print_dpi_aware_line_decoration"
                    )
                }
                if (format.strikethrough) styled.setSpan(StrikethroughSpan(), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                format.textColor?.let { styled.setSpan(ForegroundColorSpan(it), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE) }
                format.highlightColor?.let { styled.setSpan(BackgroundColorSpan(it), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE) }
                format.fontFamily?.takeIf { it.isNotBlank() }?.let { family ->
                    // DOCX font names describe the source document. NotebookFontConfig
                    // is the selected output typography and must win for both scripts;
                    // applying an OOXML TypefaceRunSpan here used to undo Kalam after
                    // the script-specific spans had already been assigned.
                    D0xDiagnostics.record(
                        "DOCX_FONT_FAMILY_OVERRIDDEN_BY_NOTEBOOK",
                        "requestedFamily" to family,
                        "sourceFamilyCategory" to resolveDocxFontFamilyName(family),
                        "appliedToOutput" to false,
                        "outputTypefacePolicy" to "script_specific_notebook_fonts",
                        "start" to start,
                        "endExclusive" to end
                    )
                }
                format.fontSizePt?.let { points ->
                    val pixels = (points * dpi / 72f * physicalScaleFactor).toInt().coerceIn(8, 360)
                    styled.setSpan(AbsoluteSizeSpan(pixels, false), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }

        // StaticLayout already contains the guide-aware line height. Do not
        // round it a second time.
        fun lineAdvance(layout: StaticLayout, line: Int): Int =
            (layout.getLineBottom(line) - layout.getLineTop(line)).coerceAtLeast(1)

        fun androidAlignment(alignment: TextAlignment): Layout.Alignment = when (alignment) {
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
            TextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
            else -> Layout.Alignment.ALIGN_NORMAL
        }

        fun applyParagraphAlignmentSpans(
            styled: SpannableStringBuilder,
            sourceText: String,
            alignments: List<TextAlignment>
        ) {
            var start = 0
            var index = 0
            while (start <= sourceText.length && index < alignments.size) {
                val newline = sourceText.indexOf('\n', start)
                val end = if (newline >= 0) newline + 1 else sourceText.length
                if (end > start) {
                    styled.setSpan(
                        AlignmentSpan.Standard(androidAlignment(alignments[index])),
                        start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                index++
                if (newline < 0) break
                start = newline + 1
            }
        }

        fun buildLayout(text: CharSequence, paint: TextPaint, width: Int, alignment: TextAlignment): StaticLayout {
            val androidAlignment = when (alignment) {
                TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                TextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
                TextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            // Measure and draw the same complete styled line. The guide span
            // enlarges the line box before layout; it never re-shapes script runs.
            val layoutText = if (paragraphLineGuidePitchPx == null || text.isEmpty()) {
                text
            } else {
                SpannableStringBuilder(text).apply {
                    setSpan(
                        NotebookGuideLineHeightSpan(paragraphLineGuidePitchPx),
                        0,
                        length,
                        SpannableStringBuilder.SPAN_INCLUSIVE_INCLUSIVE
                    )
                }
            }
            return StaticLayout.Builder.obtain(layoutText, 0, layoutText.length, paint, width)
                .setAlignment(androidAlignment)
                .setIncludePad(false)
                .setLineSpacing(0f, 1f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setJustificationMode(
                    if (alignment == TextAlignment.JUSTIFY) Layout.JUSTIFICATION_MODE_INTER_WORD
                    else Layout.JUSTIFICATION_MODE_NONE
                )
                .build()
        }

        /**
         * Draw a contiguous range from one already-shaped StaticLayout.
         * Multi-line paragraphs are translated once per page segment, not once
         * per line, preserving Android's original relative baselines and shaping.
         */
        fun drawLayoutSegment(
            target: Canvas,
            layout: StaticLayout,
            firstLine: Int,
            endLineExclusive: Int,
            x: Float,
            segmentTopY: Float,
            clipWidth: Float
        ) {
            require(firstLine >= 0 && endLineExclusive > firstLine &&
                endLineExclusive <= layout.lineCount)
            val layoutTop = layout.getLineTop(firstLine).toFloat()
            val layoutBottom = layout.getLineBottom(endLineExclusive - 1).toFloat()
            target.save()
            try {
                target.clipRect(
                    x,
                    segmentTopY,
                    x + clipWidth,
                    segmentTopY + (layoutBottom - layoutTop)
                )
                target.translate(x, segmentTopY - layoutTop)
                target.clipRect(0f, layoutTop, clipWidth, layoutBottom)
                layout.draw(target)
            } finally {
                target.restore()
            }
        }

        /**
         * Paginate one immutable StaticLayout. Each page receives a single
         * contiguous draw/clip operation, preserving the original layout's
         * relative line baselines and mixed-script shaping context.
         */
        fun drawPaginatedLayout(
            layout: StaticLayout,
            x: Float,
            width: Float,
            blockIndex: Int,
            alignmentName: String
        ) {
            var firstLine = 0
            while (firstLine < layout.lineCount) {
                val firstAdvance = lineAdvance(layout, firstLine)
                if (cursorY + firstAdvance > bottom && cursorY > top) nextPage()

                val firstLineOnPage = firstLine
                val segmentTopY = cursorY
                val pageIndex = completedPageCount + 1
                var endLineExclusive = firstLineOnPage

                while (endLineExclusive < layout.lineCount) {
                    val advance = lineAdvance(layout, endLineExclusive)
                    if (endLineExclusive > firstLineOnPage && cursorY + advance > bottom) break
                    cursorY += advance
                    endLineExclusive++
                    if (cursorY >= bottom) break
                }

                // Avoid leaving a single final line of a paragraph on the
                // next page when moving one line back creates a balanced split.
                val remainingAfterSegment = layout.lineCount - endLineExclusive
                val linesOnSegment = endLineExclusive - firstLineOnPage
                if (remainingAfterSegment == 1) {
                    if (linesOnSegment >= 3) {
                        // Move one line forward so the next page receives at
                        // least two lines instead of a single orphan.
                        val movedLine = endLineExclusive - 1
                        cursorY -= lineAdvance(layout, movedLine)
                        endLineExclusive--
                        D0xDiagnostics.record(
                            "PARAGRAPH_WIDOW_PREVENTED",
                            "blockIndex" to blockIndex,
                            "movedLineIndex" to movedLine,
                            "pageIndex" to pageIndex,
                            "movedLineCount" to 1
                        )
                    } else if (segmentTopY > top) {
                        // If moving only one line would strand a single line
                        // on the current page, move the whole short segment.
                        cursorY = segmentTopY
                        D0xDiagnostics.record(
                            "PARAGRAPH_WIDOW_PREVENTED",
                            "blockIndex" to blockIndex,
                            "movedLineIndex" to firstLineOnPage,
                            "pageIndex" to pageIndex,
                            "movedLineCount" to linesOnSegment
                        )
                        nextPage()
                        continue
                    }
                }
                if (endLineExclusive == firstLineOnPage) {
                    if (cursorY > top) {
                        nextPage()
                        continue
                    }
                    val oversized = lineAdvance(layout, firstLineOnPage)
                    D0xDiagnostics.record(
                        "LAYOUT_LINE_EXCEEDS_PAGE",
                        "blockIndex" to blockIndex,
                        "lineIndex" to firstLineOnPage,
                        "lineHeightPx" to oversized,
                        "availableHeightPx" to (bottom - top)
                    )
                    cursorY += oversized
                    endLineExclusive++
                }

                drawLayoutSegment(
                    canvas, layout, firstLineOnPage, endLineExclusive,
                    x, segmentTopY, width
                )
                pageHasContent = true
                D0xDiagnostics.record(
                    "LAYOUT_PAGE_SEGMENT",
                    "blockIndex" to blockIndex,
                    "pageIndex" to pageIndex,
                    "alignment" to alignmentName,
                    "firstLine" to firstLineOnPage,
                    "endLineExclusive" to endLineExclusive,
                    "lineStartOffset" to layout.getLineStart(firstLineOnPage),
                    "lineEndOffset" to layout.getLineEnd(endLineExclusive - 1),
                    "layoutSegmentHeightPx" to (
                        layout.getLineBottom(endLineExclusive - 1) -
                            layout.getLineTop(firstLineOnPage)
                    ),
                    "placedHeightPx" to (cursorY - segmentTopY),
                    "topY" to segmentTopY,
                    "bottomY" to cursorY,
                    "widthPx" to width
                )
                firstLine = endLineExclusive
                if (firstLine < layout.lineCount && cursorY >= bottom) nextPage()
            }
        }

        /**
         * When a paragraph fits on one page, draw the original StaticLayout
         * directly in one canvas operation. This avoids introducing a page
         * segment clip at the final glyph row; the same layout still drives
         * height and page placement. Only paragraphs which must cross a page
         * boundary use the contiguous segment renderer above.
         */
        fun estimateTableRowHeights(table: TableBlock): List<Float> {
            val columns = table.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: return emptyList()
            val widths = if (pageStyle.template == NotebookPageTemplate.DOT_GRID) {
                calculateGridColumnWidthsPx(contentWidth, columns, dotGridSpacing)
            } else {
                val standard = contentWidth / columns
                List(columns) { col ->
                    if (col == columns - 1) contentWidth - standard * col else standard
                }
            }
            val padding = calculateTableCellPaddingPx(dpi, printSettings.contentScalePercent).toFloat()
            val maxImageHeight = (bottom - top) * 0.42f
            return table.rows.mapIndexed { rowIndex, row ->
                val cellHeights = (0 until columns).map { col ->
                    val cellWidth = widths[col].toFloat()
                    val text = row.getOrNull(col).orEmpty()
                    val style = table.cellStyles[rowIndex to col]
                    val paint = createPaint(
                        ParagraphRole.BODY,
                        bold = rowIndex < table.headerRows
                    )
                    val styled = SpannableStringBuilder(text)
                    applyDevanagariTypeface(styled, text, 0, paint.typeface?.style ?: Typeface.NORMAL)
                    applyTextFormats(styled, style?.formats.orEmpty(), 0)
                    applyParagraphAlignmentSpans(styled, text, style?.paragraphAlignments.orEmpty())
                    val layout = buildLayout(
                        styled,
                        paint,
                        (cellWidth - padding * 2).toInt().coerceAtLeast(80),
                        style?.alignment ?: TextAlignment.START
                    )
                    val textHeight = if (text.isEmpty()) 0f else layout.height.toFloat()
                    val image = table.cellImages[rowIndex to col]
                    val imageWidthRequested = image?.let {
                        (it.requestedWidthPx ?: it.bitmap.width).toFloat() * dpiScale
                    } ?: 0f
                    val imageHeightRequested = image?.let {
                        (it.requestedHeightPx ?: it.bitmap.height).toFloat() * dpiScale
                    } ?: 0f
                    val maxImageWidth = (cellWidth - padding * 2).coerceAtLeast(80f)
                    val imageScale = if (
                        image != null && imageWidthRequested > 0f && imageHeightRequested > 0f
                    ) {
                        min(
                            1f,
                            min(
                                maxImageWidth / imageWidthRequested,
                                maxImageHeight / imageHeightRequested
                            )
                        )
                    } else 0f
                    val imageHeight = imageHeightRequested * imageScale
                    textHeight +
                        (if (image != null) imageHeight + if (textHeight > 0f) padding else 0f else 0f) +
                        padding * 2f
                }
                max(cellHeights.maxOrNull() ?: 0f, padding * 2f)
            }
        }

        fun estimateNextSectionKeepHeight(
            nextBlockIndex: Int,
            width: Int,
            precedingLayoutHeight: Float
        ): Float {
            val usableHeight = (bottom - top).toFloat()
            var simulatedY = cursorY + precedingLayoutHeight
            var paragraphHeight = 0f
            var paragraphCount = 0
            var firstParagraphFirstLine = 0f
            var scanIndex = nextBlockIndex
            var foundTable: TableBlock? = null
            var tableRowHeights: List<Float> = emptyList()
            var tableIndex = -1

            // A section can be Heading -> description paragraph(s) -> table.
            // Keep the intervening prose with the heading when the combined
            // group fits on a fresh page. Stop at another heading, image,
            // explicit page break, or unrelated block.
            while (scanIndex < document.blocks.size) {
                when (val next = document.blocks[scanIndex]) {
                    is ParagraphBlock -> {
                        if (
                            next.role == ParagraphRole.TITLE ||
                            next.role == ParagraphRole.HEADING ||
                            next.role == ParagraphRole.SUBTITLE
                        ) break

                        val marker = when (next.role) {
                            ParagraphRole.BULLET -> "• "
                            ParagraphRole.NUMBERED -> "1. "
                            else -> ""
                        }
                        val paint = createPaint(next.role)
                        val styled = SpannableStringBuilder(marker).append(next.text)
                        applyDevanagariTypeface(
                            styled,
                            next.text,
                            marker.length,
                            paint.typeface?.style ?: Typeface.NORMAL
                        )
                        applyTextFormats(styled, next.formats, marker.length)
                        val indent = if (
                            next.role == ParagraphRole.BULLET ||
                            next.role == ParagraphRole.NUMBERED
                        ) ((5f + next.listLevel * 5f) * mmScale).toInt() else 0
                        val paragraphLayout = buildLayout(
                            styled,
                            paint,
                            (contentWidth - indent).coerceAtLeast(100),
                            next.alignment
                        )
                        if (paragraphLayout.lineCount == 0) {
                            scanIndex++
                            continue
                        }
                        if (paragraphCount == 0) {
                            firstParagraphFirstLine = lineAdvance(paragraphLayout, 0).toFloat()
                        }
                        paragraphHeight += paragraphLayout.height.toFloat()
                        simulatedY += paragraphLayout.height
                        paragraphCount++
                        scanIndex++
                        if (simulatedY - cursorY > usableHeight) break
                    }
                    is TableBlock -> {
                        foundTable = next
                        tableIndex = scanIndex
                        tableRowHeights = estimateTableRowHeights(next)
                        break
                    }
                    else -> break
                }
            }

            if (paragraphCount == 0 && foundTable == null) {
                val next = document.blocks.getOrNull(nextBlockIndex)
                if (next is ImageBlock) {
                    return min(
                        ((next.requestedHeightPx ?: 180) * dpiScale),
                        usableHeight * 0.20f
                    )
                }
                return 0f
            }

            if (foundTable == null) {
                val fullParagraphGroup = paragraphHeight
                val keep = if (precedingLayoutHeight + fullParagraphGroup <= usableHeight) {
                    fullParagraphGroup
                } else {
                    firstParagraphFirstLine
                }
                D0xDiagnostics.record(
                    "HEADING_SECTION_KEEP_ESTIMATE",
                    "headingBlockIndex" to (nextBlockIndex - 1),
                    "paragraphCount" to paragraphCount,
                    "paragraphHeightPx" to paragraphHeight,
                    "reservedHeightPx" to keep,
                    "tableBlockIndex" to -1,
                    "keptDescriptionGroup" to (keep == fullParagraphGroup)
                )
                return keep
            }

            val table = requireNotNull(foundTable)
            val totalTableHeight = tableRowHeights.sum()
            val tableStartY = if (pageStyle.template == NotebookPageTemplate.DOT_GRID) {
                snapUpToGridPx(ceil(simulatedY.toDouble()).toInt(), top, dotGridSpacing).toFloat()
            } else {
                simulatedY
            }
            val tableSnapOffset = tableStartY - simulatedY
            if (pageStyle.template == NotebookPageTemplate.DOT_GRID) {
                D0xDiagnostics.record(
                    "TABLE_GRID_START_ESTIMATE",
                    "blockIndex" to tableIndex,
                    "beforeY" to simulatedY,
                    "snappedY" to tableStartY,
                    "advancePx" to tableSnapOffset,
                    "backwardSnap" to (tableStartY < simulatedY)
                )
            }
            val fullGroupHeight =
                paragraphHeight + tableSnapOffset + totalTableHeight
            val keepRows = if (
                precedingLayoutHeight + fullGroupHeight <= usableHeight &&
                totalTableHeight <= usableHeight
            ) {
                tableRowHeights.size
            } else {
                (table.headerRows.coerceIn(0, tableRowHeights.size) + 1)
                    .coerceAtMost(tableRowHeights.size)
            }
            val minimumTableHeight = tableRowHeights.take(keepRows).sum()
            var reservedHeight = paragraphHeight + tableSnapOffset + minimumTableHeight

            // If the whole prose-plus-table group is taller than a page, keep
            // the heading with the first description line and table header/data
            // rows only when the combined minimum group actually fits.
            if (precedingLayoutHeight + reservedHeight > usableHeight) {
                reservedHeight = if (paragraphCount > 0) {
                    firstParagraphFirstLine + tableSnapOffset + minimumTableHeight
                } else {
                    tableSnapOffset + minimumTableHeight
                }
            }
            if (precedingLayoutHeight + reservedHeight > usableHeight && paragraphCount > 0) {
                reservedHeight = firstParagraphFirstLine
            }

            D0xDiagnostics.record(
                "HEADING_SECTION_KEEP_ESTIMATE",
                "headingBlockIndex" to (nextBlockIndex - 1),
                "paragraphCount" to paragraphCount,
                "paragraphHeightPx" to paragraphHeight,
                "tableBlockIndex" to tableIndex,
                "tableRowCount" to table.rows.size,
                "tableHeightPx" to totalTableHeight,
                "reservedTableRows" to keepRows,
                "tableSnapOffsetPx" to tableSnapOffset,
                "reservedHeightPx" to reservedHeight,
                "keptWholeTable" to (keepRows == tableRowHeights.size),
                "keptDescriptionGroup" to (reservedHeight >= paragraphHeight + minimumTableHeight + tableSnapOffset)
            )
            return reservedHeight
        }

        fun hasPrecedingSectionHeading(tableBlockIndex: Int): Boolean {
            var index = tableBlockIndex - 1
            while (index >= 0) {
                when (val previous = document.blocks[index]) {
                    is ParagraphBlock -> {
                        if (
                            previous.role == ParagraphRole.TITLE ||
                            previous.role == ParagraphRole.HEADING ||
                            previous.role == ParagraphRole.SUBTITLE
                        ) return true
                        if (
                            previous.role != ParagraphRole.BODY &&
                            previous.role != ParagraphRole.BULLET &&
                            previous.role != ParagraphRole.NUMBERED
                        ) return false
                    }
                    else -> return false
                }
                index--
            }
            return false
        }

        fun drawCompleteLayout(
            layout: StaticLayout,
            x: Float,
            width: Float,
            blockIndex: Int,
            alignmentName: String,
            keepWithNextHeight: Float = 0f
        ) {
            val layoutHeight = layout.height.toFloat()
            val usablePageHeight = (bottom - top).toFloat()
            if (layoutHeight > usablePageHeight) {
                drawPaginatedLayout(layout, x, width, blockIndex, alignmentName)
                return
            }
            if (cursorY + layoutHeight + keepWithNextHeight > bottom && cursorY > top) {
                D0xDiagnostics.record(
                    "HEADING_KEPT_WITH_NEXT",
                    "blockIndex" to blockIndex,
                    "headingHeightPx" to layoutHeight,
                    "reservedNextBlockHeightPx" to keepWithNextHeight,
                    "remainingPageHeightPx" to (bottom - cursorY)
                )
                nextPage()
            }

            val placedTop = cursorY
            val pageIndex = completedPageCount + 1
            canvas.save()
            try {
                canvas.clipRect(x, placedTop, x + width, placedTop + layoutHeight)
                canvas.translate(x, placedTop)
                canvas.clipRect(0f, 0f, width, layoutHeight)
                layout.draw(canvas)
            } finally {
                canvas.restore()
            }
            cursorY += layoutHeight
            pageHasContent = true
            D0xDiagnostics.record(
                "LAYOUT_COMPLETE_PAGE",
                "blockIndex" to blockIndex,
                "pageIndex" to pageIndex,
                "alignment" to alignmentName,
                "lineCount" to layout.lineCount,
                "layoutHeightPx" to layout.height,
                "topY" to placedTop,
                "bottomY" to cursorY,
                "widthPx" to width
            )
        }

        var listNumber = 0
        for ((blockIndex, block) in document.blocks.withIndex()) {
            D0xDiagnostics.record(
                "DOCUMENT_BLOCK_START",
                "blockIndex" to blockIndex,
                "blockType" to block.javaClass.simpleName
            )
            when (block) {
                is ParagraphBlock -> {
                    if (block.role == ParagraphRole.NUMBERED) listNumber++ else if (block.role != ParagraphRole.BULLET) listNumber = 0
                    val marker = when (block.role) {
                        ParagraphRole.NUMBERED -> "$listNumber. "
                        ParagraphRole.BULLET -> "• "
                        else -> ""
                    }
                    val styled = SpannableStringBuilder(marker).append(block.text)
                    val paint = createPaint(block.role)
                    val devaStyle = paint.typeface?.style ?: Typeface.NORMAL
                    applyDevanagariTypeface(styled, block.text, marker.length, devaStyle)
                    applyTextFormats(styled, block.formats, marker.length)
                    val indent = if (block.role == ParagraphRole.NUMBERED || block.role == ParagraphRole.BULLET) {
                        ((5f + block.listLevel * 5f) * mmScale).toInt()
                    } else 0
                    val width = (contentWidth - indent).coerceAtLeast(100)
                    val layout = buildLayout(styled, paint, width, block.alignment)
                    D0xDiagnostics.record(
                        "PARAGRAPH_LAYOUT",
                        "blockIndex" to blockIndex,
                        "role" to block.role.name,
                        "alignment" to block.alignment.name,
                        "characterCount" to block.text.length,
                        "listLevel" to block.listLevel,
                        "formatRangeCount" to block.formats.size,
                        "formatRanges" to block.formats.map { range ->
                            mapOf(
                                "start" to range.start,
                                "endExclusive" to range.endExclusive,
                                "bold" to range.bold,
                                "italic" to range.italic,
                                "underline" to range.underline,
                                "strikethrough" to range.strikethrough,
                                "textColorArgb" to range.textColor,
                                "highlightColorArgb" to range.highlightColor,
                                "fontFamily" to range.fontFamily,
                                "fontSizePt" to range.fontSizePt
                            )
                        },
                        "devanagariRangeCount" to findDevanagariRanges(block.text).size,
                        "lineCount" to layout.lineCount,
                        "layoutWidthPx" to width,
                        "layoutHeightPx" to layout.height,
                        "layoutTopY" to cursorY,
                        "firstBaselinePx" to if (layout.lineCount > 0) layout.getLineBaseline(0) else 0,
                        "lastBaselinePx" to if (layout.lineCount > 0) layout.getLineBaseline(layout.lineCount - 1) else 0,
                        "fontSizePx" to paint.textSize,
                        "font" to paint.typeface.toString()
                    )
                    pageHasContent = true
                    for (line in 0 until layout.lineCount) {
                        D0xDiagnostics.record(
                            "TEXT_LINE_METRICS",
                            "blockIndex" to blockIndex,
                            "lineIndex" to line,
                            "startOffset" to layout.getLineStart(line),
                            "endOffset" to layout.getLineEnd(line),
                            "lineTop" to layout.getLineTop(line),
                            "baseline" to layout.getLineBaseline(line),
                            "lineBottom" to layout.getLineBottom(line),
                            "lineAscent" to layout.getLineAscent(line),
                            "lineDescent" to layout.getLineDescent(line),
                            "lineWidth" to layout.getLineWidth(line),
                            "lineLeft" to layout.getLineLeft(line),
                            "lineRight" to layout.getLineRight(line),
                            "paragraphDirection" to layout.getParagraphDirection(line),
                            "advancePx" to lineAdvance(layout, line)
                        )
                    }
                    val keepWithNextHeight = if (
                        block.role == ParagraphRole.TITLE ||
                        block.role == ParagraphRole.HEADING ||
                        block.role == ParagraphRole.SUBTITLE
                    ) estimateNextSectionKeepHeight(
                        blockIndex + 1,
                        width,
                        layout.height.toFloat()
                    ) else 0f
                    drawCompleteLayout(
                        layout, (left + indent).toFloat(), width.toFloat(),
                        blockIndex, block.alignment.name, keepWithNextHeight
                    )
                }
                is TableBlock -> {
                    listNumber = 0
                    val columnCount = block.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                    val isDotGridTable = pageStyle.template == NotebookPageTemplate.DOT_GRID
                    if (isDotGridTable) {
                        val unalignedTableStartY = cursorY
                        val snappedTableStartY = snapUpToGridPx(
                            ceil(unalignedTableStartY.toDouble()).toInt(),
                            top,
                            dotGridSpacing
                        ).toFloat()
                        val gridAdvance = snappedTableStartY - unalignedTableStartY
                        D0xDiagnostics.record(
                            "TABLE_GRID_START_FORWARD",
                            "blockIndex" to blockIndex,
                            "beforeY" to unalignedTableStartY,
                            "snappedY" to snappedTableStartY,
                            "advancePx" to gridAdvance,
                            "backwardSnap" to (gridAdvance < 0f)
                        )
                        cursorY = snappedTableStartY
                    }
                    val columnWidths = if (isDotGridTable) {
                        calculateGridColumnWidthsPx(contentWidth, columnCount, dotGridSpacing)
                    } else {
                        val standardWidth = contentWidth / columnCount
                        List(columnCount) { col ->
                            if (col == columnCount - 1) contentWidth - standardWidth * col else standardWidth
                        }
                    }
                    val columnLefts = ArrayList<Float>(columnCount)
                    var xCursor = left.toFloat()
                    columnWidths.forEach { width ->
                        columnLefts.add(xCursor)
                        xCursor += width
                    }
                    val tableLeft = left.toFloat()
                    val tableRight = xCursor
                    // Fixed physical cell inset. Grid pitch is a guide metric,
                    // never a table padding value.
                    val padding = calculateTableCellPaddingPx(
                        dpi,
                        printSettings.contentScalePercent
                    ).toFloat()
                    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.rgb(115, 139, 158)
                        strokeWidth = 2.0f * dpiScale
                        style = Paint.Style.STROKE
                    }
                    D0xDiagnostics.record(
                        "TABLE_LAYOUT_START",
                        "blockIndex" to blockIndex,
                        "rowCount" to block.rows.size,
                        "columnCount" to columnCount,
                        "tableTopY" to cursorY,
                        "tableLeft" to tableLeft,
                        "tableRight" to tableRight,
                        "paddingPx" to padding,
                        "columnWidthsPx" to columnWidths
                    )
                    data class PreparedCell(
                        val layout: StaticLayout,
                        val image: ImageBlock?,
                        val imageWidth: Float,
                        val imageHeight: Float,
                        val textHeight: Float,
                        val backgroundColor: Int?
                    )
                    val preparedRows = block.rows.mapIndexed { rowIndex, row ->
                        val cells = (0 until columnCount).map { col ->
                            val cellWidth = columnWidths[col].toFloat()
                            val text = row.getOrNull(col).orEmpty()
                            val cellStyle = block.cellStyles[rowIndex to col]
                            val cellPaint = if (rowIndex < block.headerRows) {
                                createPaint(ParagraphRole.BODY, bold = true)
                            } else createPaint(ParagraphRole.BODY)
                            cellPaint.color = resolveDefaultInkColor(
                                cellStyle?.backgroundColor ?: renderBackgroundColor
                            )
                            val styledCell = SpannableStringBuilder(text)
                            applyDevanagariTypeface(styledCell, text, 0, cellPaint.typeface?.style ?: Typeface.NORMAL)
                            applyTextFormats(styledCell, cellStyle?.formats.orEmpty(), 0)
                            applyParagraphAlignmentSpans(
                                styledCell, text, cellStyle?.paragraphAlignments.orEmpty()
                            )
                            val cellAlignment = cellStyle?.alignment ?: TextAlignment.START
                            val cellTextWidth = (cellWidth - padding * 2).toInt().coerceAtLeast(80)
                            val cellLayout = buildLayout(
                                styledCell, cellPaint, cellTextWidth, cellAlignment
                            )
                            val textHeight = if (text.isEmpty()) 0f else cellLayout.height.toFloat()
                            val cellImage = block.cellImages[rowIndex to col]
                            val maxImageWidth = (cellWidth - padding * 2).coerceAtLeast(80f)
                            val maxImageHeight = (bottom - top) * 0.42f
                            val requestedImageWidth = cellImage?.let {
                                (it.requestedWidthPx ?: it.bitmap.width).toFloat() * dpiScale
                            } ?: 0f
                            val requestedImageHeight = cellImage?.let {
                                (it.requestedHeightPx ?: it.bitmap.height).toFloat() * dpiScale
                            } ?: 0f
                            val imageScale = if (
                                cellImage != null && requestedImageWidth > 0f && requestedImageHeight > 0f
                            ) {
                                min(
                                    1f,
                                    min(
                                        maxImageWidth / requestedImageWidth,
                                        maxImageHeight / requestedImageHeight
                                    )
                                )
                            } else 0f
                            val imageWidth = requestedImageWidth * imageScale
                            val imageHeight = requestedImageHeight * imageScale
                            D0xDiagnostics.record(
                                "TABLE_CELL_LAYOUT",
                                "blockIndex" to blockIndex,
                                "rowIndex" to rowIndex,
                                "columnIndex" to col,
                                "characterCount" to text.length,
                                "alignment" to cellAlignment.name,
                                "paragraphAlignments" to cellStyle?.paragraphAlignments?.map { it.name },
                                "formatRangeCount" to (cellStyle?.formats?.size ?: 0),
                                "lineCount" to if (text.isEmpty()) 0 else cellLayout.lineCount,
                                "layoutWidthPx" to cellTextWidth,
                                "layoutHeightPx" to textHeight,
                                "paddingPx" to padding,
                                "imageWidthPx" to imageWidth,
                                "imageHeightPx" to imageHeight,
                                "imageRequestedWidthPx" to requestedImageWidth,
                                "imageRequestedHeightPx" to requestedImageHeight,
                                "imageDpiScale" to dpiScale,
                                "hasBackground" to (cellStyle?.backgroundColor != null)
                            )
                            PreparedCell(
                                cellLayout,
                                cellImage,
                                imageWidth,
                                imageHeight,
                                textHeight,
                                cellStyle?.backgroundColor
                            )
                        }
                        val rowHeightRaw = cells.maxOfOrNull { cell ->
                            cell.textHeight +
                                (if (cell.image != null) {
                                    cell.imageHeight + if (cell.textHeight > 0f) padding else 0f
                                } else 0f) +
                                padding * 2f
                        } ?: (guidePitchPx ?: 1).toFloat()
                        // Table row height follows its actual shaped cell
                        // content plus the fixed physical padding. It is never
                        // rounded up to dot-grid pitch: doing so made the same
                        // table up to 2x taller in dot-grid mode.
                        val minimumRowHeight = (padding * 2f).coerceAtLeast(1f)
                        val rowHeight = max(minimumRowHeight, rowHeightRaw)
                        D0xDiagnostics.record(
                            "TABLE_ROW_GEOMETRY",
                            "blockIndex" to blockIndex,
                            "rowIndex" to rowIndex,
                            "rowHeightRawPx" to rowHeightRaw,
                            "rowHeightPx" to rowHeight,
                            "minimumPhysicalPaddingPx" to minimumRowHeight,
                            "template" to pageStyle.template.name,
                            "rowHeightSnappedToGrid" to false
                        )
                        cells to max(minimumRowHeight, rowHeight)
                    }
                    val repeatedHeaderCount = block.headerRows.coerceIn(0, preparedRows.size)
                    val totalHeight = preparedRows.sumOf { it.second.toDouble() }.toFloat()
                    D0xDiagnostics.record(
                        "TABLE_TOTAL_GEOMETRY",
                        "blockIndex" to blockIndex,
                        "totalHeightPx" to totalHeight,
                        "availablePageHeightPx" to (bottom - top),
                        "tableStartY" to cursorY
                    )
                    val previousBlockIsHeading = hasPrecedingSectionHeading(blockIndex)
                    if (
                        totalHeight <= (bottom - top).toFloat() &&
                        cursorY + totalHeight > bottom &&
                        cursorY > top &&
                        !previousBlockIsHeading
                    ) {
                        D0xDiagnostics.record(
                            "TABLE_MOVED_TO_NEXT_PAGE",
                            "blockIndex" to blockIndex,
                            "precedingSectionHeading" to previousBlockIsHeading,
                            "totalHeightPx" to totalHeight,
                            "remainingPageHeightPx" to (bottom - cursorY)
                        )
                        nextPage()
                    } else if (previousBlockIsHeading) {
                        D0xDiagnostics.record(
                            "TABLE_KEPT_WITH_PRECEDING_HEADING",
                            "blockIndex" to blockIndex,
                            "totalHeightPx" to totalHeight,
                            "remainingPageHeightPx" to (bottom - cursorY)
                        )
                    }
                    var segmentTop = cursorY

                    fun drawTableSideBorders(target: Canvas, segmentStart: Float, segmentEnd: Float) {
                        target.drawLine(tableLeft, segmentStart, tableLeft, segmentEnd, borderPaint)
                        for (edge in 1 until columnCount) {
                            target.drawLine(columnLefts[edge], segmentStart, columnLefts[edge], segmentEnd, borderPaint)
                        }
                        target.drawLine(tableRight, segmentStart, tableRight, segmentEnd, borderPaint)
                    }

                    fun drawTableRow(
                        rowIndex: Int,
                        cells: List<PreparedCell>,
                        rowHeight: Float,
                        repeated: Boolean = false
                    ) {
                        for (col in 0 until columnCount) {
                            val cell = cells[col]
                            val background = cell.backgroundColor ?: renderBackgroundColor
                            val cellLeft = columnLefts[col]
                            val cellRight = cellLeft + columnWidths[col]
                            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = background
                                style = Paint.Style.FILL
                            }
                            canvas.drawRect(cellLeft, cursorY, cellRight, cursorY + rowHeight, fill)
                            D0xDiagnostics.record(
                                "TABLE_CELL_SURFACE_PAINTED",
                                "blockIndex" to blockIndex,
                                "rowIndex" to rowIndex,
                                "columnIndex" to col,
                                "left" to cellLeft,
                                "top" to cursorY,
                                "right" to cellRight,
                                "bottom" to (cursorY + rowHeight),
                                "backgroundArgb" to background,
                                "explicitCellShading" to (cell.backgroundColor != null),
                                "repeatedHeader" to repeated
                            )
                        }

                        canvas.drawLine(tableLeft, cursorY, tableRight, cursorY, borderPaint)
                        for (col in 0 until columnCount) {
                            val cell = cells[col]
                            val cellLeft = columnLefts[col]
                            val cellWidth = columnWidths[col].toFloat()
                            val cellRight = cellLeft + cellWidth
                            val textX = cellLeft + padding
                            if (cell.textHeight > 0f && cell.layout.lineCount > 0) {
                                drawLayoutSegment(
                                    canvas,
                                    cell.layout,
                                    0,
                                    cell.layout.lineCount,
                                    textX,
                                    cursorY + padding,
                                    (cellWidth - padding * 2).coerceAtLeast(80f)
                                )
                            }
                            cell.image?.let { imageBlock ->
                                check(!imageBlock.bitmap.isRecycled) {
                                    "Table cell image $rowIndex/$col was recycled before rendering."
                                }
                                val imageTop = if (cell.textHeight > 0f) {
                                    cursorY + padding + cell.textHeight + padding
                                } else cursorY + (rowHeight - cell.imageHeight) / 2f
                                // Centre the bitmap in the cell. Dot-grid snapping
                                // can push images outside narrow cell bounds.
                                val imageLeft = cellLeft + (cellWidth - cell.imageWidth) / 2f
                                val destination = RectF(
                                    imageLeft,
                                    imageTop,
                                    imageLeft + cell.imageWidth,
                                    imageTop + cell.imageHeight
                                )
                                val imageClip = RectF(
                                    cellLeft + padding,
                                    cursorY + padding,
                                    cellRight - padding,
                                    cursorY + rowHeight - padding
                                )
                                canvas.save()
                                try {
                                    canvas.clipRect(imageClip)
                                    canvas.drawBitmap(
                                        imageBlock.bitmap,
                                        null,
                                        destination,
                                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                                    )
                                } finally {
                                    canvas.restore()
                                }
                                D0xDiagnostics.record(
                                    "TABLE_CELL_IMAGE_DRAWN",
                                    "blockIndex" to blockIndex,
                                    "rowIndex" to rowIndex,
                                    "columnIndex" to col,
                                    "pageIndex" to (completedPageCount + 1),
                                    "sourceWidthPx" to imageBlock.bitmap.width,
                                    "sourceHeightPx" to imageBlock.bitmap.height,
                                    "requestedWidthPx" to imageBlock.requestedWidthPx,
                                    "requestedHeightPx" to imageBlock.requestedHeightPx,
                                    "destination" to listOf(destination.left, destination.top, destination.right, destination.bottom),
                                    "clip" to listOf(imageClip.left, imageClip.top, imageClip.right, imageClip.bottom),
                                    "insideCell" to (destination.left >= imageClip.left &&
                                        destination.top >= imageClip.top &&
                                        destination.right <= imageClip.right &&
                                        destination.bottom <= imageClip.bottom),
                                    "recycled" to imageBlock.bitmap.isRecycled
                                )
                            }
                        }
                        cursorY += rowHeight
                        pageHasContent = true
                        canvas.drawLine(tableLeft, cursorY, tableRight, cursorY, borderPaint)
                        D0xDiagnostics.record(
                            if (repeated) "TABLE_HEADER_ROW_REPEATED" else "TABLE_ROW_RENDERED",
                            "blockIndex" to blockIndex,
                            "rowIndex" to rowIndex,
                            "pageIndex" to (completedPageCount + 1),
                            "topY" to (cursorY - rowHeight),
                            "bottomY" to cursorY,
                            "rowHeightPx" to rowHeight,
                            "columnCount" to cells.size,
                            "repeated" to repeated
                        )
                    }

                    fun repeatTableHeaders(requiredFollowingRowHeight: Float) {
                        if (repeatedHeaderCount <= 0) return
                        val requiredHeaderHeight = preparedRows.take(repeatedHeaderCount)
                            .sumOf { it.second.toDouble() }.toFloat()
                        if (requiredHeaderHeight + requiredFollowingRowHeight > bottom - top) {
                            D0xDiagnostics.record(
                                "TABLE_HEADER_REPEAT_SKIPPED_FOR_TALL_ROW",
                                "blockIndex" to blockIndex,
                                "requiredHeaderHeightPx" to requiredHeaderHeight,
                                "followingRowHeightPx" to requiredFollowingRowHeight,
                                "usablePageHeightPx" to (bottom - top)
                            )
                            return
                        }
                        val repeatedTop = cursorY
                        for (headerIndex in 0 until repeatedHeaderCount) {
                            val (headerCells, headerHeight) = preparedRows[headerIndex]
                            drawTableRow(headerIndex, headerCells, headerHeight, repeated = true)
                        }
                        D0xDiagnostics.record(
                            "TABLE_HEADERS_REPEATED",
                            "blockIndex" to blockIndex,
                            "pageIndex" to (completedPageCount + 1),
                            "headerRowCount" to repeatedHeaderCount,
                            "topY" to repeatedTop,
                            "bottomY" to cursorY
                        )
                    }

                    canvas.drawLine(tableLeft, segmentTop, tableRight, segmentTop, borderPaint)
                    pageHasContent = true
                    for ((rowIndex, rowData) in preparedRows.withIndex()) {
                        val (cells, rowHeight) = rowData
                        if (rowHeight > bottom - top) {
                            D0xDiagnostics.record(
                                "TABLE_ROW_EXCEEDS_PAGE",
                                "blockIndex" to blockIndex,
                                "rowIndex" to rowIndex,
                                "rowHeightPx" to rowHeight,
                                "usablePageHeightPx" to (bottom - top)
                            )
                        }
                        if (cursorY + rowHeight > bottom && cursorY > top) {
                            drawTableSideBorders(canvas, segmentTop, cursorY)
                            D0xDiagnostics.record(
                                "TABLE_ROW_PAGE_BREAK",
                                "blockIndex" to blockIndex,
                                "rowIndex" to rowIndex,
                                "pageIndex" to (completedPageCount + 1),
                                "rowHeightPx" to rowHeight
                            )
                            nextPage()
                            segmentTop = cursorY
                            canvas.drawLine(tableLeft, segmentTop, tableRight, segmentTop, borderPaint)
                            if (rowIndex >= repeatedHeaderCount) repeatTableHeaders(rowHeight)
                        }
                        drawTableRow(rowIndex, cells, rowHeight)
                    }
                    drawTableSideBorders(canvas, segmentTop, cursorY)
                    cursorY += blockFlowGapPx.toFloat()
                }
                is PageBreakBlock -> {
                    D0xDiagnostics.record(
                        "EXPLICIT_PAGE_BREAK",
                        "blockIndex" to blockIndex,
                        "source" to block.source,
                        "currentPageIndex" to (completedPageCount + 1),
                        "cursorY" to cursorY
                    )
                    if (cursorY > top || completedPageCount > 0) nextPage()
                }
                is ImageBlock -> {
                    listNumber = 0
                    val image = block.bitmap
                    val maxWidth = contentWidth.toFloat()
                    val requestedWidth = block.requestedWidthPx?.toFloat()?.takeIf { it > 0f }
                        ?.times(dpiScale) ?: maxWidth
                    val requestedHeight = block.requestedHeightPx?.toFloat()?.takeIf { it > 0f }
                        ?.times(dpiScale)
                    val maxHeight = (bottom - top) * 0.45f
                    val scaleByWidth = min(maxWidth, requestedWidth) / image.width.toFloat()
                    val scaleByHeight = (requestedHeight ?: maxHeight) / image.height.toFloat()
                    val scale = min(scaleByWidth, min(scaleByHeight, maxHeight / image.height.toFloat()))
                    val drawWidth = image.width * scale
                    val drawHeight = image.height * scale
                    ensureRoom(drawHeight + blockFlowGapPx)
                    if (cursorY + drawHeight > bottom) nextPage()
                    val imageLeft = left + (contentWidth - drawWidth) / 2f
                    val dest = RectF(imageLeft, cursorY, imageLeft + drawWidth, cursorY + drawHeight)
                    canvas.drawBitmap(image, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    pageHasContent = true
                    D0xDiagnostics.record(
                        "IMAGE_BLOCK_RENDERED",
                        "blockIndex" to blockIndex,
                        "pageIndex" to (completedPageCount + 1),
                        "sourceWidthPx" to image.width,
                        "sourceHeightPx" to image.height,
                        "drawWidthPx" to drawWidth,
                        "drawHeightPx" to drawHeight,
                        "x" to imageLeft,
                        "y" to cursorY
                    )
                    val requestedNextY = cursorY + drawHeight + blockFlowGapPx
                    cursorY = when (pageStyle.template) {
                        NotebookPageTemplate.DOT_GRID ->
                            snapUpToGridPx(requestedNextY.toInt(), top, dotGridSpacing).toFloat()
                        NotebookPageTemplate.RULED ->
                            top.toFloat() + ceil((requestedNextY - top) / ruledSpacing).toInt() * ruledSpacing.toFloat()
                        NotebookPageTemplate.PLAIN -> requestedNextY
                    }
                }
            }
            D0xDiagnostics.record(
                "DOCUMENT_BLOCK_COMPLETE",
                "blockIndex" to blockIndex,
                "blockType" to block.javaClass.simpleName,
                "currentPageIndex" to (completedPageCount + 1),
                "cursorY" to cursorY,
                "elapsedMs" to (SystemClock.elapsedRealtime() - renderStartedAtMs)
            )
        }

        if (pageHasContent || completedPageCount == 0) {
            D0xDiagnostics.record(
                "PAGE_FINALIZED_LAYOUT",
                "pageIndex" to (completedPageCount + 1),
                "lastContentY" to cursorY,
                "usableTopY" to top,
                "usableBottomY" to bottom,
                "overflowPx" to (cursorY - bottom).coerceAtLeast(0f)
            )
            publishPage(bitmap)
        } else {
            if (!bitmap.isRecycled) bitmap.recycle()
            D0xDiagnostics.record("TRAILING_EMPTY_PAGE_SUPPRESSED", "pageIndex" to (completedPageCount + 1))
        }
        D0xDiagnostics.record(
            "RENDER_COMPLETE",
            "pageCount" to completedPageCount,
            "blockCount" to document.blocks.size,
            "characterCount" to document.characterCount,
            "pageSizePx" to (pageWidth.toString() + "x" + pageHeight),
            "dpi" to dpi,
            "elapsedMs" to (SystemClock.elapsedRealtime() - renderStartedAtMs),
            "heapUsedBytes" to (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()),
            "nativeHeapAllocatedBytes" to Debug.getNativeHeapAllocatedSize(),
            "nativeHeapFreeBytes" to Debug.getNativeHeapFreeSize(),
            "processPssKb" to Debug.getPss(),
            "pageBitmapAllocationBytes" to totalPageBitmapBytes,
            "peakPageBitmapAllocationBytes" to peakPageBitmapBytes,
            "streamedPageDelivery" to (onPageRendered != null)
        )
        return pages
        } catch (_: FirstPagePreviewReady) {
            if (!bitmap.isRecycled) bitmap.recycle()
            pages.forEach { page -> if (!page.isRecycled) page.recycle() }
            D0xDiagnostics.record(
                "FIRST_PAGE_PREVIEW_COMPLETE",
                "pageIndex" to 1,
                "fullResolutionPageRecycled" to true
            )
            return pages
        } catch (failure: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            pages.forEach { page -> if (!page.isRecycled) page.recycle() }
            D0xDiagnostics.recordFailure(
                "RENDER_ABORTED",
                failure,
                "completedPageCount" to completedPageCount,
                "streamedPageDelivery" to (onPageRendered != null)
            )
            throw failure
        }
    }

    /**
     * Stream each rendered page through StreamingImagePdfWriter immediately.
     * No Android PdfDocument page objects or previous page bitmaps are retained.
     */
    fun renderToPdf(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        pageStyle: NotebookPageStyle,
        output: java.io.OutputStream,
        printSettings: NotebookPrintSettings = NotebookPrintSettings(),
        onPageProgress: ((Int) -> Unit)? = null
    ): Int {
        // PdfDocument retains completed native page operations until writeTo(),
        // which caused memory to grow with every 600-DPI page. This writer
        // compresses and appends each page image immediately to the PDF stream.
        val pdfWriter = StreamingImagePdfWriter(
            output,
            printSettings.pdfWidthPoints,
            printSettings.pdfHeightPoints,
            jpegQuality = 98
        )
        var pageCount = 0
        renderEachPage(document, fonts, pageStyle, printSettings) { bitmap, sourcePageIndex ->
            if (!isPageIncludedInRange(sourcePageIndex, printSettings.pageRange)) {
                D0xDiagnostics.record(
                    "PDF_PAGE_SKIPPED_BY_RANGE",
                    "sourcePageIndex" to sourcePageIndex,
                    "range" to printSettings.pageRange
                )
                return@renderEachPage
            }
            D0xDiagnostics.record(
                "PDF_PAGE_SERIALIZATION_START",
                "sourcePageIndex" to sourcePageIndex,
                "outputPageIndex" to (pageCount + 1),
                "sourceWidthPx" to bitmap.width,
                "sourceHeightPx" to bitmap.height,
                "sourceAllocationBytes" to bitmap.allocationByteCount,
                "pdfWidthPt" to printSettings.pdfWidthPoints,
                "pdfHeightPt" to printSettings.pdfHeightPoints,
                "writer" to "StreamingImagePdfWriter"
            )
            pdfWriter.addPage(bitmap, sourcePageIndex)
            pageCount++
            D0xDiagnostics.record(
                "PDF_PAGE_SERIALIZATION_COMPLETE",
                "sourcePageIndex" to sourcePageIndex,
                "outputPageIndex" to pageCount,
                "success" to true,
                "sourceBitmapRecycledAfterCallback" to true,
                "retainedPdfPage" to false
            )
            onPageProgress?.invoke(pageCount)
        }
        check(pageCount > 0) { "The document produced no PDF pages." }
        val writtenPages = pdfWriter.finish()
        check(writtenPages == pageCount) { "PDF page count changed during serialization." }
        D0xDiagnostics.record(
            "PDF_DOCUMENT_SERIALIZATION_COMPLETE",
            "pageCount" to pageCount,
            "streamedSourceBitmaps" to true,
            "retainedPdfPageBitmaps" to 0,
            "writer" to "StreamingImagePdfWriter"
        )
        return pageCount
    }

    /**
     * Stream lossless PNG pages directly into a ZIP. Each source bitmap is
     * recycled by renderEachPage immediately after compression completes.
     */
    fun renderToPngZip(
        document: NotebookDocument,
        fonts: NotebookFontConfig,
        pageStyle: NotebookPageStyle,
        output: java.io.OutputStream,
        printSettings: NotebookPrintSettings = NotebookPrintSettings(),
        onPageProgress: ((Int) -> Unit)? = null
    ): Int {
        val zip = ZipOutputStream(output)
        var pageCount = 0
        try {
            renderEachPage(document, fonts, pageStyle, printSettings) { bitmap, index ->
                if (!isPageIncludedInRange(index, printSettings.pageRange)) {
                    D0xDiagnostics.record("PNG_PAGE_SKIPPED_BY_RANGE", "sourcePageIndex" to index, "range" to printSettings.pageRange)
                    return@renderEachPage
                }
                val outputPageIndex = pageCount + 1
                val entryName = "page-${index.toString().padStart(3, '0')}.png"
                zip.putNextEntry(ZipEntry(entryName))
                D0xDiagnostics.record(
                    "PNG_PAGE_SERIALIZATION_START",
                    "pageIndex" to index,
                    "outputPageIndex" to outputPageIndex,
                    "widthPx" to bitmap.width,
                    "heightPx" to bitmap.height,
                    "sourceAllocationBytes" to bitmap.allocationByteCount
                )
                val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
                check(compressed) { "PNG encoding failed for $entryName" }
                pageCount = outputPageIndex
                D0xDiagnostics.record(
                    "PNG_PAGE_SERIALIZATION_COMPLETE",
                    "pageIndex" to index,
                    "outputPageIndex" to outputPageIndex,
                    "success" to true,
                    "sourceBitmapRecycledAfterCallback" to true
                )
                onPageProgress?.invoke(outputPageIndex)
            }
            check(pageCount > 0) { "The document produced no PNG pages." }
            zip.finish()
            zip.flush()
            return pageCount
        } finally {
            // Do not close the caller-owned output stream; the caller owns it.
            runCatching { zip.finish() }
            runCatching { zip.flush() }
        }
    }

    /**
     * Writes each rendered page as a separate lossless full-resolution PNG in a ZIP.
     * Page bitmaps remain owned by the caller and must be recycled after export.
     */
    fun writePngZip(pages: List<Bitmap>, output: java.io.OutputStream) {
        val zip = ZipOutputStream(output)
        pages.forEachIndexed { index, bitmap ->
            val entryName = "page-${(index + 1).toString().padStart(3, '0')}.png"
            zip.putNextEntry(ZipEntry(entryName))
            D0xDiagnostics.record(
                "PNG_PAGE_SERIALIZATION_START",
                "pageIndex" to (index + 1),
                "widthPx" to bitmap.width,
                "heightPx" to bitmap.height
            )
            val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
            zip.closeEntry()
            D0xDiagnostics.record(
                "PNG_PAGE_SERIALIZATION_COMPLETE",
                "pageIndex" to (index + 1),
                "success" to compressed
            )
            check(compressed) { "PNG encoding failed for $entryName" }
        }
        zip.finish()
        zip.flush()
    }

    fun writeImagePdf(pages: List<Bitmap>, output: java.io.OutputStream) {
        val pdf = android.graphics.pdf.PdfDocument()
        try {
            pages.forEachIndexed { i, bitmap ->
                D0xDiagnostics.record(
                    "PDF_PAGE_SERIALIZATION_START",
                    "pageIndex" to (i + 1),
                    "sourceWidthPx" to bitmap.width,
                    "sourceHeightPx" to bitmap.height,
                    "pdfWidthPt" to 595,
                    "pdfHeightPt" to 842
                )
                val info = android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, i + 1).create()
                val page = pdf.startPage(info)
                page.canvas.drawBitmap(bitmap, null, Rect(0, 0, 595, 842), Paint(Paint.FILTER_BITMAP_FLAG))
                pdf.finishPage(page)
                D0xDiagnostics.record(
                    "PDF_PAGE_SERIALIZATION_COMPLETE",
                    "pageIndex" to (i + 1),
                    "success" to true
                )
            }
            pdf.writeTo(output)
            D0xDiagnostics.record("PDF_DOCUMENT_SERIALIZATION_COMPLETE", "pageCount" to pages.size)
        } finally {
            pdf.close()
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }
}
