package com.projectd0x.notebook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.io.File

@RunWith(AndroidJUnit4::class)
class NotebookRendererVisualTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun fonts(): NotebookFontConfig =
        NotebookFontConfig.withKalamForLatin(
            Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        )

    private fun renderOnePage(document: NotebookDocument, style: NotebookPageStyle): Bitmap {
        val pages = NotebookRenderer.render(document, fonts(), style)
        assertEquals("Fixture should fit on one A4 page", 1, pages.size)
        return pages.single()
    }

    private fun assertIdentical(a: Bitmap, b: Bitmap) {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val rowA = IntArray(a.width)
        val rowB = IntArray(b.width)
        for (y in 0 until a.height) {
            a.getPixels(rowA, 0, a.width, 0, y, a.width, 1)
            b.getPixels(rowB, 0, b.width, 0, y, b.width, 1)
            assertTrue("Plain output changed at row $y", rowA.contentEquals(rowB))
        }
    }

    private class ReferenceTypefaceRunSpan(
        private val face: Typeface,
        localeTag: String
    ) : MetricAffectingSpan() {
        private val locale = Locale.forLanguageTag(localeTag)

        override fun updateMeasureState(textPaint: TextPaint) {
            textPaint.typeface = face
            textPaint.textLocale = locale
        }

        override fun updateDrawState(textPaint: TextPaint) {
            textPaint.typeface = face
            textPaint.textLocale = locale
        }
    }

    private fun referenceStyledText(
        text: String,
        fonts: NotebookFontConfig,
        guidePitch: Int?
    ): SpannableStringBuilder {
        val styled = SpannableStringBuilder(text)
        findDevanagariRanges(text).forEach { range ->
            styled.setSpan(
                ReferenceTypefaceRunSpan(fonts.devanagariTypeface, fonts.devanagariLocaleTag),
                range.start,
                range.endExclusive,
                SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        guidePitch?.let { pitch ->
            styled.setSpan(
                NotebookGuideLineHeightSpan(pitch),
                0,
                styled.length,
                SpannableStringBuilder.SPAN_INCLUSIVE_INCLUSIVE
            )
        }
        return styled
    }

    private fun referenceLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        alignment: TextAlignment = TextAlignment.START
    ): StaticLayout {
        val androidAlignment = when (alignment) {
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
            TextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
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

    private fun isDarkInk(pixel: Int): Boolean =
        Color.red(pixel) < 100 && Color.green(pixel) < 115 && Color.blue(pixel) < 135

    private fun assertDarkMasksEqual(
        actual: Bitmap,
        expected: Bitmap,
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        message: String
    ) {
        var mismatches = 0
        var minMismatchX = Int.MAX_VALUE
        var maxMismatchX = Int.MIN_VALUE
        var minMismatchY = Int.MAX_VALUE
        var maxMismatchY = Int.MIN_VALUE
        val mismatchRows = sortedMapOf<Int, Int>()
        val mismatchSamples = ArrayList<String>()
        for (y in top until top + height) {
            for (x in left until left + width) {
                val actualInk = isDarkInk(actual.getPixel(x, y))
                val expectedInk = isDarkInk(expected.getPixel(x, y))
                if (actualInk != expectedInk) {
                    mismatches++
                    minMismatchX = minOf(minMismatchX, x)
                    maxMismatchX = maxOf(maxMismatchX, x)
                    minMismatchY = minOf(minMismatchY, y)
                    maxMismatchY = maxOf(maxMismatchY, y)
                    mismatchRows[y] = (mismatchRows[y] ?: 0) + 1
                    if (mismatchSamples.size < 48) {
                        val side = if (actualInk) "A" else "E"
                        mismatchSamples.add("$x,$y:$side")
                    }
                }
            }
        }
        // Keep the raster threshold strict. Include exact mismatch geometry
        // in the failure so baseline, glyph-edge and clipping differences can
        // be distinguished from the next emulator report without guesswork.
        val allowedRasterEdgePixels = maxOf(2, (width * height) / 100_000)
        val bounds = if (mismatches == 0) "none" else
            "$minMismatchX,$minMismatchY-$maxMismatchX,$maxMismatchY"
        val rowCounts = mismatchRows.entries.joinToString(",") { "${it.key}:${it.value}" }
        assertTrue(
            "$message (mismatched pixels=$mismatches, allowed=$allowedRasterEdgePixels, bounds=$bounds, rows=[$rowCounts], samples=$mismatchSamples)",
            mismatches <= allowedRasterEdgePixels
        )
    }

    private data class InkBounds(val top: Int, val bottom: Int)

    private fun findDarkInk(bitmap: Bitmap, yStart: Int, yEnd: Int, xStart: Int, xEnd: Int): InkBounds? {
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        var found = false
        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.red(pixel) < 100 &&
                    Color.green(pixel) < 115 &&
                    Color.blue(pixel) < 135
                ) {
                    minY = minOf(minY, y)
                    maxY = maxOf(maxY, y)
                    found = true
                }
            }
        }
        return if (found) InkBounds(minY, maxY) else null
    }

    private fun mm(value: Float): Int = (value * 300f / 25.4f).toInt()

    /**
     * Reproduce the renderer's page underlay before drawing reference text.
     * Pixel comparisons must include the real dot-grid behind anti-aliased
     * glyph edges; a blank ivory reference changes edge compositing.
     */
    private fun drawPageBackground(canvas: Canvas, style: NotebookPageStyle) {
        canvas.drawColor(style.backgroundColor)
        if (style.template != NotebookPageTemplate.DOT_GRID) return

        val left = mm(style.leftMarginMm)
        val right = 2480 - mm(style.rightMarginMm)
        val top = mm(style.topMarginMm)
        val bottom = 3508 - mm(style.bottomMarginMm)
        val pitch = mm(style.dotGridSpacingMm)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.guideColor
            this.style = Paint.Style.FILL
        }
        var y = top.toFloat()
        while (y <= bottom) {
            var x = left.toFloat()
            while (x <= right) {
                canvas.drawCircle(x, y, style.dotRadiusPx, dotPaint)
                x += pitch
            }
            y += pitch
        }
    }

    // The renderer preserves full font metrics and advances to the next whole
    // guide interval. A 5 mm grid can legitimately require two dot intervals
    // for the bundled font, so tests must inspect the actual occupied band.
    private fun expectedLineAdvancePx(
        text: String,
        style: NotebookPageStyle,
        widthPx: Int,
        bold: Boolean = false
    ): Int {
        val typeface = fonts().latinTypeface
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = 38f
            this.typeface = Typeface.create(
                typeface,
                if (bold) Typeface.BOLD else Typeface.NORMAL
            )
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        assertEquals("Fixture text should remain on one line", 1, layout.lineCount)

        val lineHeight = (layout.getLineBottom(0) - layout.getLineTop(0)).coerceAtLeast(1)
        if (style.template != NotebookPageTemplate.RULED) return lineHeight
        val pitch = mm(style.ruledLineSpacingMm)
        val intervals = ((lineHeight + pitch - 1) / pitch).coerceAtLeast(1)
        return intervals * pitch
    }

    @Test
    fun mixedScriptParagraphMatchesNativeStaticLayoutShaping() {
        val style = NotebookPageStyle.dotGrid()
        val fontConfig = fonts()
        val text = "भारत India"
        val document = NotebookDocument(listOf(ParagraphBlock(text)), characterCount = text.length)
        val effectiveStyle = effectiveNotebookPageStyle(style, document)
        val page = renderOnePage(document, style)
        val expected = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
        try {
            drawPageBackground(Canvas(expected), effectiveStyle)
            val left = mm(style.leftMarginMm)
            val top = mm(style.topMarginMm)
            val right = mm(style.rightMarginMm)
            val width = 2480 - left - right
            val pitch = mm(effectiveStyle.dotGridSpacingMm)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = resolveDefaultInkColor(effectiveStyle.backgroundColor)
                textSize = 38f
                typeface = Typeface.create(fontConfig.latinTypeface, Typeface.NORMAL)
            }
            val layout = referenceLayout(referenceStyledText(text, fontConfig, null), paint, width)
            assertEquals("Mixed-script reference must occupy one visual line", 1, layout.lineCount)

            val expectedCanvas = Canvas(expected)
            expectedCanvas.translate(left.toFloat(), top.toFloat())
            expectedCanvas.clipRect(0f, 0f, width.toFloat(), layout.getLineBottom(0).toFloat())
            layout.draw(expectedCanvas)

            assertDarkMasksEqual(
                page, expected, left, top, width, layout.getLineBottom(0),
                "Notebook output must match Android's native Hindi-English shaping"
            )
        } finally {
            page.recycle()
            expected.recycle()
        }
    }

    @Test
    fun multilineMixedScriptParagraphMatchesSingleNativeStaticLayoutDraw() {
        val style = NotebookPageStyle.dotGrid()
        val fontConfig = fonts()
        val text = ("भारत India हिन्दी English क्षत्रिय notebook rendering " +
            "मिश्रित भाषा paragraph alignment and shaping परीक्षण। ").repeat(5)
        val document = NotebookDocument(listOf(ParagraphBlock(text)), characterCount = text.length)
        val effectiveStyle = effectiveNotebookPageStyle(style, document)
        val page = renderOnePage(document, style)
        val expected = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
        try {
            drawPageBackground(Canvas(expected), effectiveStyle)
            val left = mm(style.leftMarginMm)
            val top = mm(style.topMarginMm)
            val right = mm(style.rightMarginMm)
            val width = 2480 - left - right
            val pitch = mm(effectiveStyle.dotGridSpacingMm)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = resolveDefaultInkColor(effectiveStyle.backgroundColor)
                textSize = 38f
                typeface = Typeface.create(fontConfig.latinTypeface, Typeface.NORMAL)
            }
            val layout = referenceLayout(referenceStyledText(text, fontConfig, null), paint, width)
            assertTrue("Fixture must wrap onto multiple native layout lines", layout.lineCount >= 3)
            val expectedCanvas = Canvas(expected)
            expectedCanvas.translate(left.toFloat(), top.toFloat())
            expectedCanvas.clipRect(0f, 0f, width.toFloat(), layout.height.toFloat())
            layout.draw(expectedCanvas)
            assertDarkMasksEqual(
                page, expected, left, top, width, layout.height,
                "Multi-line mixed-script output must retain one native layout's baseline geometry"
            )
        } finally {
            page.recycle()
            expected.recycle()
        }
    }

    @Test
    fun mixedScriptTableCellsMatchNativeStaticLayoutShaping() {
        val style = NotebookPageStyle.dotGrid()
        val fontConfig = fonts()
        val values = listOf("भारत India", "India भारत")
        val document = NotebookDocument(
            listOf(TableBlock(rows = listOf(values), headerRows = 0)),
            characterCount = values.sumOf { it.length }
        )
        val effectiveStyle = effectiveNotebookPageStyle(style, document)
        val page = renderOnePage(document, style)
        val expected = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
        try {
            drawPageBackground(Canvas(expected), effectiveStyle)
            val left = mm(style.leftMarginMm)
            val top = mm(style.topMarginMm)
            val pitch = mm(effectiveStyle.dotGridSpacingMm)
            val right = mm(style.rightMarginMm)
            val contentWidth = 2480 - left - right
            val widths = calculateGridColumnWidthsPx(contentWidth, 2, pitch)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = resolveDefaultInkColor(effectiveStyle.backgroundColor)
                textSize = 38f
                typeface = Typeface.create(fontConfig.latinTypeface, Typeface.NORMAL)
            }

            val cellPadding = calculateTableCellPaddingPx(300, 100)
            val layouts = values.mapIndexed { index, value ->
                referenceLayout(
                    referenceStyledText(value, fontConfig, null),
                    paint,
                    widths[index] - 2 * cellPadding
                )
            }
            val rowHeight = (layouts.maxOfOrNull { it.height } ?: 0) + 2 * cellPadding

            val expectedCanvas = Canvas(expected)
            var cellLeft = left
            for (index in values.indices) {
                expectedCanvas.save()
                expectedCanvas.translate(
                    (cellLeft + cellPadding).toFloat(),
                    (top + cellPadding).toFloat()
                )
                expectedCanvas.clipRect(
                    0f, 0f,
                    (widths[index] - 2 * cellPadding).toFloat(),
                    layouts[index].height.toFloat()
                )
                layouts[index].draw(expectedCanvas)
                expectedCanvas.restore()
                cellLeft += widths[index]
            }

            assertDarkMasksEqual(
                page, expected, left, top, contentWidth, rowHeight,
                "Table cells must match the same native shaping used to measure their rows"
            )
        } finally {
            page.recycle()
            expected.recycle()
        }
    }

    @Test
    fun plainOutputIsPixelIdenticalWhenNotebookGuidesChange() {
        val image = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(50, 100, 150))
        }
        val document = NotebookDocument(
            listOf(
                ParagraphBlock("Plain natural typography: भारत India quality अच्छी है।"),
                ParagraphBlock("cat quality playing jumping good happy psychology"),
                TableBlock(
                    rows = listOf(listOf("Name", "Description"), listOf("Alpha", "Natural line spacing")),
                    cellStyles = mapOf((0 to 0) to TableCellStyle(backgroundColor = 0xFF4472C4.toInt()))
                ),
                ImageBlock(image),
                ParagraphBlock("Text after an image stays in natural document flow.")
            ),
            characterCount = 180
        )
        val aStyle = NotebookPageStyle.plain().copy(
            ruledLineSpacingMm = 4f,
            dotGridSpacingMm = 2f,
            guideColor = 0xFF00FF00.toInt()
        )
        val bStyle = aStyle.copy(
            ruledLineSpacingMm = 16f,
            dotGridSpacingMm = 12f,
            guideColor = 0xFFFF0000.toInt()
        )
        val a = renderOnePage(document, aStyle)
        val b = renderOnePage(document, bStyle)
        try {
            assertIdentical(a, b)
        } finally {
            a.recycle()
            b.recycle()
            image.recycle()
        }
    }

    @Test
    fun ruledAndDotGridKeepDescenderHeavyLinesInsideSeparateGuideBands() {
        val document = NotebookDocument(
            listOf(
                ParagraphBlock("cat quality playing jumping good happy psychology"),
                ParagraphBlock("CAT CAFE MOON")
            ),
            characterCount = 58
        )
        for (style in listOf(NotebookPageStyle.ruled(), NotebookPageStyle.dotGrid())) {
            val effectiveStyle = effectiveNotebookPageStyle(style, document)
            val page = renderOnePage(document, style)
            try {
                val upper = mm(effectiveStyle.topMarginMm)
                val pitch = mm(effectiveStyle.ruledLineSpacingMm)
                val left = mm(style.leftMarginMm) + 4
                val right = 2480 - mm(style.rightMarginMm) - 4
                val contentWidth = 2480 - mm(style.leftMarginMm) - mm(style.rightMarginMm)
                val firstAdvance = expectedLineAdvancePx(
                    "cat quality playing jumping good happy psychology", effectiveStyle, contentWidth
                )
                val secondAdvance = expectedLineAdvancePx("CAT CAFE MOON", effectiveStyle, contentWidth)
                if (style.template == NotebookPageTemplate.RULED) {
                    assertEquals("Ruled text must land on a writing guide row", 0, firstAdvance % pitch)
                    assertEquals("Ruled text must land on a writing guide row", 0, secondAdvance % pitch)
                } else {
                    assertTrue(
                        "Dot-grid text should use natural font metrics rather than whole dot intervals",
                        firstAdvance < mm(effectiveStyle.dotGridSpacingMm) * 2
                    )
                    assertTrue(
                        "Dot-grid text should use natural font metrics rather than whole dot intervals",
                        secondAdvance < mm(effectiveStyle.dotGridSpacingMm) * 2
                    )
                }

                val first = findDarkInk(page, upper, upper + firstAdvance, left, right)
                    ?: throw AssertionError("No first-line ink on ${style.template}")
                val secondStart = upper + firstAdvance
                val second = findDarkInk(page, secondStart, secondStart + secondAdvance, left, right)
                    ?: throw AssertionError("No second-line ink on ${style.template}")
                assertTrue("First line must remain inside its natural/layout band on ${style.template}", first.top >= upper)
                assertTrue("First line must remain inside its natural/layout band on ${style.template}", first.bottom < upper + firstAdvance)
                assertTrue("Second line must remain inside its natural/layout band on ${style.template}", second.bottom < secondStart + secondAdvance)
                assertTrue("Adjacent text lines must not overlap on ${style.template}", first.bottom < second.top)
            } finally {
                page.recycle()
            }
        }
    }
    @Test
    fun longMixedScriptParagraphAndWrappedTableCellPaginateWithoutDroppingPages() {
        val style = NotebookPageStyle.ruled()
        val longText = buildString {
            repeat(35) { index ->
                append("परीक्षण ")
                append("Hindi-English mixed-script rendering ")
                append("भारत ")
                append(index)
                append(" — यह संयुक्ताक्षर क्षत्रिय और हिन्दी का layout परीक्षण है। ")
            }
        }
        val table = TableBlock(
            rows = listOf(
                listOf("शीर्षक Header", "Alignment"),
                listOf(
                    "भारत India हिन्दी English क्षत्रिय ".repeat(14),
                    "Second cell paragraph with wrapping and numbers 1234567890. ".repeat(12)
                )
            ),
            cellStyles = mapOf(
                (0 to 0) to TableCellStyle(alignment = TextAlignment.CENTER),
                (1 to 0) to TableCellStyle(alignment = TextAlignment.JUSTIFY),
                (1 to 1) to TableCellStyle(alignment = TextAlignment.END)
            )
        )
        val pages = NotebookRenderer.render(
            NotebookDocument(
                listOf(ParagraphBlock(longText, TextAlignment.JUSTIFY), table),
                characterCount = longText.length + table.rows.sumOf { row -> row.sumOf { it.length } }
            ),
            fonts(),
            style
        )
        try {
            assertTrue("Long mixed-script fixture must paginate", pages.size >= 2)
            pages.forEachIndexed { index, page ->
                assertEquals("page $index width", 2480, page.width)
                assertEquals("page $index height", 3508, page.height)
                var inkPixels = 0
                for (y in mm(style.topMarginMm) until 3508 - mm(style.bottomMarginMm) step 4) {
                    for (x in mm(style.leftMarginMm) until 2480 - mm(style.rightMarginMm) step 4) {
                        val pixel = page.getPixel(x, y)
                        if (Color.red(pixel) < 110 && Color.green(pixel) < 120 && Color.blue(pixel) < 140) {
                            inkPixels++
                        }
                    }
                }
                assertTrue("Page $index must contain content ink", inkPixels > 10)
            }
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun trailingExplicitPageBreakDoesNotCreateBlankFinalPage() {
        val pages = NotebookRenderer.render(
            NotebookDocument(
                listOf(ParagraphBlock("Before page break"), PageBreakBlock()),
                characterCount = 19
            ),
            fonts(),
            NotebookPageStyle.ruled()
        )
        try {
            assertEquals("A terminal page break must not produce an empty PDF page", 1, pages.size)
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun streamedPageRenderingRecyclesEveryFullResolutionBitmap() {
        val style = NotebookPageStyle.plain()
        val paragraph = "Streaming memory regression. भारत और English mixed-script content must remain correctly shaped and paginated. ".repeat(18)
        val document = NotebookDocument(
            blocks = List(8) { ParagraphBlock(paragraph) },
            characterCount = paragraph.length * 8
        )
        val delivered = ArrayList<Bitmap>()
        var lastPageIndex = 0
        val pageCount = NotebookRenderer.renderEachPage(document, fonts(), style) { bitmap, pageIndex ->
            assertTrue("Delivered page bitmap must be live during its callback", !bitmap.isRecycled)
            assertEquals("Page callbacks must be sequential", lastPageIndex + 1, pageIndex)
            lastPageIndex = pageIndex
            delivered.add(bitmap)
        }

        assertTrue("Stress fixture must span multiple pages", pageCount > 1)
        assertEquals(lastPageIndex, pageCount)
        assertEquals(pageCount, delivered.size)
        assertTrue(
            "Every streamed bitmap must be recycled immediately after its callback",
            delivered.all { it.isRecycled }
        )
    }

    @Test
    fun streamingPdfAndPngZipWritersProduceCompleteArtifacts() {
        val style = NotebookPageStyle.plain()
        val document = NotebookDocument(
            blocks = listOf(
                ParagraphBlock("First page — पहला पृष्ठ"),
                PageBreakBlock(),
                ParagraphBlock("Second page — दूसरा पृष्ठ")
            ),
            characterCount = 48
        )

        val pdfBytes = java.io.ByteArrayOutputStream()
        val pdfPageCount = NotebookRenderer.renderToPdf(document, fonts(), style, pdfBytes)
        assertEquals(2, pdfPageCount)
        assertTrue(
            "PDF output must contain a PDF document header",
            pdfBytes.toByteArray().copyOfRange(0, 5).toString(Charsets.US_ASCII) == "%PDF-"
        )

        val zipBytes = java.io.ByteArrayOutputStream()
        val zipPageCount = NotebookRenderer.renderToPngZip(document, fonts(), style, zipBytes)
        assertEquals(2, zipPageCount)
        val entries = ArrayList<String>()
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(zipBytes.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries.add(entry.name)
                zip.closeEntry()
            }
        }
        assertEquals(listOf("page-001.png", "page-002.png"), entries)
    }

    @Test
    fun firstPageLivePreviewUsesProductionRendererAndReturnsBoundedThumbnail() {
        val text = "Live preview regression — हिंदी और English mixed text."
        val document = NotebookDocument(
            blocks = List(18) { ParagraphBlock("$text  Item $it") },
            characterCount = text.length * 18
        )
        val preview = NotebookRenderer.renderFirstPagePreview(
            document,
            fonts(),
            NotebookPageStyle.ruled(),
            NotebookPrintSettings(dpi = 150),
            maxPreviewWidthPx = 520
        )
        try {
            assertTrue("Preview must be scaled to a bounded width", preview.width <= 520)
            assertTrue("Preview must retain a portrait page shape", preview.height > preview.width)
            assertTrue("Preview thumbnail must be live", !preview.isRecycled)
        } finally {
            preview.recycle()
        }
    }

    @Test
    fun printSettingsAndPageRangeControlPdfAndPngPageGeometry() {
        val document = NotebookDocument(
            blocks = listOf(
                ParagraphBlock("Source page one"),
                PageBreakBlock(),
                ParagraphBlock("Selected source page two"),
                PageBreakBlock(),
                ParagraphBlock("Source page three")
            ),
            characterCount = 54
        )
        val settings = NotebookPrintSettings(
            paperSize = NotebookPaperSize.A5,
            orientation = NotebookOrientation.LANDSCAPE,
            dpi = 150,
            pageRange = "2",
            includeNotebookGuides = false,
            showPageNumbers = true
        )

        val pdfBytes = java.io.ByteArrayOutputStream()
        val pdfPages = NotebookRenderer.renderToPdf(
            document, fonts(), NotebookPageStyle.ruled(), pdfBytes, settings
        )
        assertEquals("Only source page 2 should be serialized", 1, pdfPages)
        assertTrue(pdfBytes.toByteArray().size > 1_000)
        assertTrue(pdfBytes.toByteArray().copyOfRange(0, 5).toString(Charsets.US_ASCII) == "%PDF-")
        val pdfText = String(pdfBytes.toByteArray(), Charsets.ISO_8859_1)
        assertTrue("PDF must use page-at-a-time JPEG image objects", pdfText.contains("/DCTDecode"))
        assertTrue("PDF image length must be stored as an indirect object", pdfText.contains("/Length 6 0 R"))
        assertTrue("PDF must have a one-page page tree for the selected range", pdfText.contains("/Count 1"))
        assertTrue("PDF must contain a valid cross-reference table", pdfText.contains("xref\n"))

        val pdfFile = File.createTempFile("d0x-streaming-test-", ".pdf", context.cacheDir)
        try {
            pdfFile.writeBytes(pdfBytes.toByteArray())
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    assertEquals("Generated PDF must open with one selected page", 1, renderer.pageCount)
                    renderer.openPage(0).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(420, page.height)
                        val raster = Bitmap.createBitmap(300, 424, Bitmap.Config.ARGB_8888)
                        try {
                            page.render(raster, Rect(0, 0, 300, 424), null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            var inkPixelCount = 0
                            for (y in 0 until raster.height step 2) {
                                for (x in 0 until raster.width step 2) {
                                    val pixel = raster.getPixel(x, y)
                                    if (Color.red(pixel) < 245 ||
                                        Color.green(pixel) < 245 ||
                                        Color.blue(pixel) < 245
                                    ) inkPixelCount++
                                }
                            }
                            assertTrue("PDF page must contain rendered page content", inkPixelCount > 0)
                        } finally {
                            raster.recycle()
                        }
                    }
                }
            }
        } finally {
            pdfFile.delete()
        }

        val zipBytes = java.io.ByteArrayOutputStream()
        val pngPages = NotebookRenderer.renderToPngZip(
            document, fonts(), NotebookPageStyle.ruled(), zipBytes, settings
        )
        assertEquals(1, pngPages)
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(zipBytes.toByteArray())).use { zip ->
            val entry = zip.nextEntry
            assertEquals("page-002.png", entry?.name)
            val page = BitmapFactory.decodeStream(zip)
            assertEquals(1240, page.width)
            assertEquals(874, page.height)
            page.recycle()
            zip.closeEntry()
            assertEquals(null, zip.nextEntry)
        }
    }

    @Test
    fun longTablesRepeatTheirHeaderAfterPageBreaks() {
        val bodyText = "Long table content must wrap across several lines while preserving Hindi भारत and English text. ".repeat(5)
        val rows = listOf(listOf("FEATURE", "DESCRIPTION")) +
            List(22) { index -> listOf("Row $index", bodyText) }
        val document = NotebookDocument(
            blocks = listOf(TableBlock(rows = rows, headerRows = 1)),
            characterCount = rows.sumOf { row -> row.sumOf { it.length } }
        )
        val pages = NotebookRenderer.render(document, fonts(), NotebookPageStyle.ruled())
        try {
            assertTrue("Fixture must span multiple pages", pages.size > 1)
            assertTrue(
                "Table header must be repeated after a page break",
                D0xDiagnostics.recentEvents(200).contains("TABLE_HEADERS_REPEATED")
            )
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun customContentScaleChangesRenderedTypographyWithoutChangingPaperDimensions() {
        val scaleText = "Scale regression — हिंदी English 123"
        val document = NotebookDocument(
            blocks = listOf(ParagraphBlock(
                scaleText,
                formats = listOf(TextFormatRange(0, scaleText.length, fontSizePt = 20f))
            )),
            characterCount = scaleText.length
        )
        val style = NotebookPageStyle.ruled()
        val actualSize = NotebookRenderer.render(
            document, fonts(), style,
            NotebookPrintSettings(contentScalePercent = 100)
        ).single()
        val enlarged = NotebookRenderer.render(
            document, fonts(), style,
            NotebookPrintSettings(contentScalePercent = 125)
        ).single()
        try {
            assertEquals(actualSize.width, enlarged.width)
            assertEquals(actualSize.height, enlarged.height)
            var differentPixels = 0
            for (y in 0 until actualSize.height step 4) {
                for (x in 0 until actualSize.width step 4) {
                    if (actualSize.getPixel(x, y) != enlarged.getPixel(x, y)) differentPixels++
                }
            }
            assertTrue("Custom scaling must visibly change page content", differentPixels > 0)
        } finally {
            actualSize.recycle()
            enlarged.recycle()
        }
    }

    @Test
    fun printCanExcludePaperBackgroundWithoutChangingTemplateStyle() {
        val darkStyle = NotebookPageStyle.plain().copy(backgroundColor = 0xFF20252B.toInt())
        val document = NotebookDocument(
            blocks = listOf(ParagraphBlock("Background toggle test")),
            characterCount = 22
        )
        val included = NotebookRenderer.render(
            document, fonts(), darkStyle,
            NotebookPrintSettings(includePaperBackground = true)
        ).single()
        val excluded = NotebookRenderer.render(
            document, fonts(), darkStyle,
            NotebookPrintSettings(includePaperBackground = false)
        ).single()
        try {
            assertEquals(0xFF20252B.toInt(), included.getPixel(2, 2))
            assertEquals(Color.WHITE, excluded.getPixel(2, 2))
            assertEquals(included.width, excluded.width)
            assertEquals(included.height, excluded.height)
        } finally {
            included.recycle()
            excluded.recycle()
        }
    }

    @Test
    fun tableCellEmbeddedImageIsVisibleInsideItsCellOnDotGridAndRuledPages() {
        val image = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        val table = TableBlock(
            rows = listOf(listOf("Text beside image", "")),
            headerRows = 0,
            cellImages = mapOf((0 to 1) to ImageBlock(image, 80, 60))
        )
        val document = NotebookDocument(listOf(table), characterCount = 17)
        for (style in listOf(NotebookPageStyle.ruled(), NotebookPageStyle.dotGrid())) {
            val pages = NotebookRenderer.render(
                document,
                fonts(),
                style,
                NotebookPrintSettings(dpi = 150)
            )
            try {
                assertEquals(1, pages.size)
                val page = pages.single()
                var magentaPixels = 0
                for (y in 0 until page.height) {
                    for (x in 0 until page.width) {
                        val pixel = page.getPixel(x, y)
                        if (Color.red(pixel) > 220 &&
                            Color.blue(pixel) > 220 &&
                            Color.green(pixel) < 80
                        ) magentaPixels++
                    }
                }
                assertTrue(
                    "Embedded table-cell image must contribute visible pixels for ${style.template}",
                    magentaPixels > 500
                )
            } finally {
                pages.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
        assertTrue(
            "Renderer must record actual table-cell image drawing",
            D0xDiagnostics.recentEvents(500).contains("TABLE_CELL_IMAGE_DRAWN")
        )
        image.recycle()
    }

    @Test
    fun largeRuledHeadingNeverPaintsOpaqueMasksOverNotebookGuides() {
        val text = "LARGE HEADING — भारत English"
        val document = NotebookDocument(
            listOf(ParagraphBlock(
                text,
                role = ParagraphRole.HEADING,
                formats = listOf(TextFormatRange(0, text.length, fontSizePt = 32f))
            )),
            text.length
        )
        D0xDiagnostics.record("RULED_MASK_REGRESSION_TEST_START")
        val pages = NotebookRenderer.render(
            document,
            fonts(),
            NotebookPageStyle.ruled(),
            NotebookPrintSettings(dpi = 300)
        )
        try {
            assertEquals(1, pages.size)
            val events = D0xDiagnostics.recentEvents(600)
            val marker = events.lastIndexOf("RULED_MASK_REGRESSION_TEST_START")
            assertTrue("Test marker must be present in diagnostics", marker >= 0)
            val eventsForThisRender = events.substring(marker)
            assertFalse(
                "Text rendering must not paint opaque background rectangles over ruled guides",
                eventsForThisRender.contains("RULED_GUIDE_MASK_APPLIED")
            )
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun headingStaysWithFollowingTableWhenTableFitsOnFreshPage() {
        val filler = (1..45).joinToString("\n") { "Prefill line $it" }
        val rows = listOf(
            listOf("ID", "FEATURE"),
            listOf("01", "Hindi shaping"),
            listOf("02", "Typography"),
            listOf("03", "Images"),
            listOf("04", "Pagination")
        )
        val document = NotebookDocument(
            blocks = listOf(
                ParagraphBlock(filler),
                ParagraphBlock("TEST MANIFEST", role = ParagraphRole.HEADING),
                ParagraphBlock(
                    "This explanatory paragraph introduces the table and must remain with its heading. " +
                        "The page should move this entire section together when the table fits on the next page."
                ),
                TableBlock(rows = rows, headerRows = 1)
            ),
            characterCount = filler.length + rows.sumOf { row -> row.sumOf { it.length } } + 13
        )
        val pages = NotebookRenderer.render(document, fonts(), NotebookPageStyle.ruled())
        try {
            assertTrue("Fixture should place the section after substantial preceding content", pages.size >= 2)
            val events = D0xDiagnostics.recentEvents(500)
            assertTrue(
                "Heading must reserve the real table height before being placed",
                events.contains("HEADING_SECTION_KEEP_ESTIMATE")
            )
            assertTrue(
                "Heading must move when the remaining page cannot contain its section group",
                events.contains("HEADING_KEPT_WITH_NEXT")
            )
            assertTrue(
                "The explanatory paragraph must be included in the measured section group",
                events.contains("paragraphCount=1")
            )
            assertTrue(
                "Table should remain associated with a heading through an intervening paragraph",
                events.contains("TABLE_KEPT_WITH_PRECEDING_HEADING")
            )
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun sixHundredDpiPageUsesReducedMemoryOpaqueSurfaceAndRecyclesIt() {
        val document = NotebookDocument(
            listOf(ParagraphBlock("600 DPI memory regression — हिंदी English")),
            characterCount = 48
        )
        var allocationBytes = 0
        var pageWidth = 0
        var pageHeight = 0
        val count = NotebookRenderer.renderEachPage(
            document,
            fonts(),
            NotebookPageStyle.plain(),
            NotebookPrintSettings(dpi = 600)
        ) { bitmap, pageIndex ->
            assertEquals(1, pageIndex)
            assertEquals(Bitmap.Config.RGB_565, bitmap.config)
            allocationBytes = bitmap.allocationByteCount
            pageWidth = bitmap.width
            pageHeight = bitmap.height
            assertTrue("A4 600-DPI output must retain 600-DPI dimensions", pageWidth >= 4960 && pageHeight >= 7015)
        }
        assertEquals(1, count)
        assertTrue(
            "Opaque RGB_565 page storage should use approximately two bytes per pixel",
            allocationBytes.toLong() <= pageWidth.toLong() * pageHeight * 2L + pageHeight.toLong() * 16L
        )
        assertTrue(
            "The delivered page bitmap must be recycled after export callback",
            D0xDiagnostics.recentEvents(300).contains("PAGE_BITMAP_RELEASED")
        )
    }

    @Test
    fun doubleUnderlineDrawsASeparateDecorationFromSingleUnderline() {
        val style = NotebookPageStyle.plain()
        val text = "Double underline"
        val singleDocument = NotebookDocument(
            listOf(ParagraphBlock(
                text,
                formats = listOf(TextFormatRange(0, text.length, underline = true, underlineStyle = "single"))
            )),
            text.length
        )
        val doubleDocument = NotebookDocument(
            listOf(ParagraphBlock(
                text,
                formats = listOf(TextFormatRange(0, text.length, underline = true, underlineStyle = "double"))
            )),
            text.length
        )
        val single = renderOnePage(singleDocument, style)
        val double = renderOnePage(doubleDocument, style)
        try {
            val left = mm(style.leftMarginMm)
            val right = 2480 - mm(style.rightMarginMm)
            val top = mm(style.topMarginMm)
            var changedPixels = 0
            for (y in top until top + 240) {
                for (x in left until right) {
                    if (single.getPixel(x, y) != double.getPixel(x, y)) changedPixels++
                }
            }
            assertTrue(
                "Double underline must produce its own visible strokes",
                changedPixels > 0
            )
        } finally {
            single.recycle()
            double.recycle()
        }
    }

    @Test
    fun tableCellsAreOpaqueAndDoNotShowNotebookDotsThroughShading() {
        val style = NotebookPageStyle.dotGrid()
        val blue = 0xFF4472C4.toInt()
        val document = NotebookDocument(
            listOf(TableBlock(
                rows = listOf(listOf("", "")),
                headerRows = 1,
                cellStyles = mapOf((0 to 1) to TableCellStyle(backgroundColor = blue))
            )),
            characterCount = 0
        )
        val effectiveStyle = effectiveNotebookPageStyle(style, document)
        val page = renderOnePage(document, style)
        try {
            val left = mm(effectiveStyle.leftMarginMm)
            val top = mm(effectiveStyle.topMarginMm)
            val pitch = mm(effectiveStyle.dotGridSpacingMm)
            val availableWidth = 2480 - left - mm(style.rightMarginMm)
            val widths = calculateGridColumnWidthsPx(availableWidth, 2, pitch)
            val cellPadding = calculateTableCellPaddingPx(300, 100)
            val sampleY = top + cellPadding + 2
            val paperCellDot = page.getPixel(left + cellPadding + 2, sampleY)
            val shadedCellDot = page.getPixel(left + widths[0] + cellPadding + 2, sampleY)
            assertEquals("Unshaded cells should have an opaque paper surface", style.backgroundColor, paperCellDot)
            assertEquals("Shaded headers should not have notebook dots painted over them", blue, shadedCellDot)
        } finally {
            page.recycle()
        }
    }

    @Test
    fun dotGridTableBordersAlignWithDotRowsAndColumns() {
        val style = NotebookPageStyle.dotGrid()
        val document = NotebookDocument(
            listOf(
                TableBlock(
                    rows = listOf(
                        listOf("Header A", "Header B"),
                        listOf("Hindi भारत", "Latin quality")
                    ),
                    cellStyles = mapOf((0 to 0) to TableCellStyle(backgroundColor = 0xFF4472C4.toInt()))
                )
            ),
            characterCount = 35
        )
        val effectiveStyle = effectiveNotebookPageStyle(style, document)
        val page = renderOnePage(document, style)
        try {
            val left = mm(effectiveStyle.leftMarginMm)
            val top = mm(effectiveStyle.topMarginMm)
            val pitch = mm(effectiveStyle.dotGridSpacingMm)
            val availableWidth = 2480 - left - mm(style.rightMarginMm)
            val widths = calculateGridColumnWidthsPx(availableWidth, 2, pitch)
            val dividerX = left + widths.first()
            assertEquals(0, (dividerX - left) % pitch)

            fun borderAt(x: Int, y: Int): Boolean {
                for (dy in -1..1) for (dx in -1..1) {
                    val pixel = page.getPixel(x + dx, y + dy)
                    if (Color.red(pixel) in 90..145 &&
                        Color.green(pixel) in 110..165 &&
                        Color.blue(pixel) in 130..185
                    ) return true
                }
                return false
            }
            assertTrue("Table divider is missing at a dot column", borderAt(dividerX, top + pitch / 2))
            val cellPadding = calculateTableCellPaddingPx(300, 100)
            val firstCellTextWidth = widths[0] - 2 * cellPadding
            val secondCellTextWidth = widths[1] - 2 * cellPadding
            val expectedTextHeight = maxOf(
                expectedLineAdvancePx("Header A", effectiveStyle, firstCellTextWidth, bold = true),
                expectedLineAdvancePx("Header B", effectiveStyle, secondCellTextWidth, bold = true)
            )
            val expectedRowHeight = maxOf(expectedTextHeight + 2 * cellPadding, 2 * cellPadding)
            val snappedRowHeight = snapUpToGridPx(expectedRowHeight, 0, pitch)
            assertTrue(
                "Dot-grid table row height must use content plus physical padding, not grid snapping",
                expectedRowHeight <= snappedRowHeight
            )
            assertTrue(
                "Table border is missing at the content-sized row boundary",
                borderAt(left + widths.first() / 2, top + expectedRowHeight)
            )
            if (snappedRowHeight > expectedRowHeight) {
                assertTrue(
                    "Table row must not be expanded to the next dot-grid interval",
                    !borderAt(left + widths.first() / 2, top + snappedRowHeight)
                )
            }

            // Cell padding remains a fixed 1.5 mm inset and is not derived
            // from the dot-grid pitch.
            val headerTextTop = top + cellPadding + 1
            val headerTextBottom = top + cellPadding + expectedTextHeight - 1
            var whiteHeaderInk = 0
            for (y in headerTextTop until headerTextBottom) {
                for (x in left + cellPadding until left + widths.first() - cellPadding) {
                    val pixel = page.getPixel(x, y)
                    if (Color.red(pixel) > 235 && Color.green(pixel) > 235 && Color.blue(pixel) > 235) {
                        whiteHeaderInk++
                    }
                }
            }
            assertTrue(
                "Blue table header should use readable white text in the padded content band",
                whiteHeaderInk > 0
            )
        } finally {
            page.recycle()
        }
    }

    private fun assertContinuousShirorekha(
        bitmap: Bitmap,
        word: String,
        style: NotebookPageStyle,
        dpi: Int
    ) {
        fun mmAtExportDpi(value: Float): Int = (value * dpi / 25.4f).toInt()
        val left = (mmAtExportDpi(style.leftMarginMm) - mmAtExportDpi(2f)).coerceAtLeast(0)
        val right = (
            bitmap.width - mmAtExportDpi(style.rightMarginMm) + mmAtExportDpi(2f)
        ).coerceAtMost(bitmap.width)
        val top = mmAtExportDpi(style.topMarginMm)
        val scanBottom = (top + mmAtExportDpi(35f)).coerceAtMost(bitmap.height)
        var inkLeft = right
        var inkRight = left - 1
        for (y in top until scanBottom) {
            for (x in left until right) {
                if (isDarkInk(bitmap.getPixel(x, y))) {
                    inkLeft = minOf(inkLeft, x)
                    inkRight = maxOf(inkRight, x)
                }
            }
        }
        assertTrue("$word must produce Devanagari ink", inkRight > inkLeft)
        val inkWidth = inkRight - inkLeft + 1
        var longestHorizontalRun = 0
        for (y in top until scanBottom) {
            var currentRun = 0
            for (x in inkLeft..inkRight) {
                if (isDarkInk(bitmap.getPixel(x, y))) {
                    currentRun++
                    longestHorizontalRun = maxOf(longestHorizontalRun, currentRun)
                } else {
                    currentRun = 0
                }
            }
        }
        assertTrue(
            "$word must retain a connected shirorekha across the word; longestRun=$longestHorizontalRun inkWidth=$inkWidth",
            longestHorizontalRun >= (inkWidth * 0.65f).toInt()
        )
    }

    @Test
    fun dotGridTableAfterDescriptionNeverSnapsBackIntoParagraph() {
        val heading = "8. Table Rendering Tests"
        val description = "Check column widths, row borders, cell padding, header shading and text wrapping."
        val table = TableBlock(
            rows = listOf(
                listOf("Header A", "Header B"),
                listOf("Hindi भारत", "Latin quality")
            ),
            headerRows = 1
        )
        val document = NotebookDocument(
            blocks = listOf(
                ParagraphBlock(heading, role = ParagraphRole.HEADING),
                ParagraphBlock(description),
                table
            ),
            characterCount = heading.length + description.length + 35
        )
        val pages = NotebookRenderer.render(document, fonts(), NotebookPageStyle.dotGrid())
        try {
            val events = D0xDiagnostics.recentEvents(600).lines()
            val estimated = events.lastOrNull { it.contains("TABLE_GRID_START_ESTIMATE") }
                ?: throw AssertionError("Section reservation must report the estimated Dot Grid table start")
            val actual = events.lastOrNull { it.contains("TABLE_GRID_START_FORWARD") }
                ?: throw AssertionError("Actual table placement must report its forward-only grid snap")

            fun field(line: String, name: String): Float {
                val match = Regex("$name=([-+]?[0-9]+(?:\\.[0-9]+)?)").find(line)
                    ?: throw AssertionError("Missing $name in diagnostic event: $line")
                return match.groupValues[1].toFloat()
            }

            val estimatedBefore = field(estimated, "beforeY")
            val estimatedTop = field(estimated, "snappedY")
            val actualBefore = field(actual, "beforeY")
            val actualTop = field(actual, "snappedY")
            assertTrue("Estimated table start must not move above preceding text", estimatedTop >= estimatedBefore)
            assertTrue("Actual table start must not move above preceding text", actualTop >= actualBefore)
            assertTrue("The forward-only table snap must never be negative", field(actual, "advancePx") >= 0f)
            assertTrue(
                "Section reservation and actual placement must agree on table alignment",
                kotlin.math.abs(estimatedTop - actualTop) <= 1f
            )
            assertTrue("Dot Grid fixture should render at least one page", pages.isNotEmpty())
        } finally {
            pages.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun devanagariWordsRetainFontNativeShirorekhaInProductionRendering() {
        val kalam = Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        val config = NotebookFontConfig.withKalamForBothScripts(kalam)
        val style = NotebookPageStyle.plain()
        val settings = NotebookPrintSettings(dpi = 300)
        val words = listOf("हिन्दी", "विद्यालय", "प्रज्ञा", "दृष्टि", "स्वतंत्रता")

        for ((index, word) in words.withIndex()) {
            val format = when (index % 3) {
                0 -> null
                1 -> TextFormatRange(0, word.length, bold = true)
                else -> TextFormatRange(0, word.length, bold = true, italic = true)
            }
            val formats = listOfNotNull(format)
            val document = NotebookDocument(
                blocks = listOf(ParagraphBlock(word, formats = formats)),
                characterCount = word.length
            )
            val actual = NotebookRenderer.render(document, config, style, settings).single()
            val expected = Bitmap.createBitmap(
                actual.width, actual.height, Bitmap.Config.ARGB_8888
            )
            try {
                expected.eraseColor(style.backgroundColor)
                val left = (style.leftMarginMm * settings.dpi / 25.4f).toInt()
                val right = (style.rightMarginMm * settings.dpi / 25.4f).toInt()
                val top = (style.topMarginMm * settings.dpi / 25.4f).toInt()
                val width = actual.width - left - right
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    color = resolveDefaultInkColor(style.backgroundColor)
                    textSize = 38f
                    typeface = Typeface.create(kalam, Typeface.NORMAL)
                    textLocale = Locale.forLanguageTag("hi-IN")
                }
                val styled = referenceStyledText(word, config, null)
                format?.let {
                    val textStyle = when {
                        it.bold && it.italic -> Typeface.BOLD_ITALIC
                        it.bold -> Typeface.BOLD
                        else -> Typeface.ITALIC
                    }
                    styled.setSpan(
                        android.text.style.StyleSpan(textStyle),
                        it.start,
                        it.endExclusive,
                        SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                val layout = referenceLayout(styled, paint, width)
                val expectedCanvas = Canvas(expected)
                expectedCanvas.translate(left.toFloat(), top.toFloat())
                layout.draw(expectedCanvas)

                // Compare production output to an independent Android StaticLayout
                // shaped with the exact selected Kalam face and hi-IN locale. The
                // previous 65%-of-total-word-width heuristic incorrectly counted
                // pre-base matra overhang as part of the headline width for दृष्टि.
                assertDarkMasksEqual(
                    actual, expected, left, top, width, layout.height,
                    "$word must preserve Android's complete font-shaped Devanagari run"
                )
                val headlineInkExists = (top until (top + layout.height)).any { y ->
                    (left until (left + width)).any { x -> isDarkInk(actual.getPixel(x, y)) }
                }
                assertTrue("$word must render visible Devanagari headline/glyph ink", headlineInkExists)
            } finally {
                actual.recycle()
                expected.recycle()
            }
        }
    }

    @Test
    fun ruledGuideRemainsVisibleAcrossWhitespaceInsideLargeTextLine() {
        val style = NotebookPageStyle.ruled()
        val dpi = 300
        val text = "A                    B"
        val format = TextFormatRange(0, text.length, fontSizePt = 32f)
        val document = NotebookDocument(
            blocks = listOf(ParagraphBlock(text, role = ParagraphRole.HEADING, formats = listOf(format))),
            characterCount = text.length
        )
        val page = NotebookRenderer.render(
            document,
            NotebookFontConfig.withKalamForBothScripts(
                Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
            ),
            style,
            NotebookPrintSettings(dpi = dpi)
        ).single()
        try {
            val left = (style.leftMarginMm * dpi / 25.4f).toInt()
            val top = (style.topMarginMm * dpi / 25.4f).toInt()
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 32f * dpi / 72f
                typeface = Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
            }
            val gapX = (
                left + paint.measureText("A") + paint.measureText("                    ") / 2f
            ).toInt().coerceIn(left + 2, page.width - 3)
            val pixel = page.getPixel(gapX, top.coerceIn(0, page.height - 1))
            fun colorDistance(a: Int, b: Int): Int =
                kotlin.math.abs(Color.red(a) - Color.red(b)) +
                    kotlin.math.abs(Color.green(a) - Color.green(b)) +
                    kotlin.math.abs(Color.blue(a) - Color.blue(b))
            assertTrue(
                "Ruled guide must remain visible in the whitespace between words; pixel=" +
                    Integer.toHexString(pixel),
                colorDistance(pixel, style.guideColor) < colorDistance(pixel, style.backgroundColor)
            )
        } finally {
            page.recycle()
        }
    }

    @Test
    fun savedKalamHindiChoiceResolvesToBundledDevanagariTypeface() {
        val kalam = Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        assertEquals(
            "Selecting Kalam handwriting for Hindi must survive the settings Save path",
            kalam,
            resolveHindiTypefaceChoice("Kalam handwriting", kalam)
        )
        assertEquals(
            "The explicit system sans-serif option must remain available",
            Typeface.create("sans-serif", Typeface.NORMAL),
            resolveHindiTypefaceChoice("System sans serif", kalam)
        )
        assertEquals(
            "The explicit system serif option must remain available",
            Typeface.create("serif", Typeface.NORMAL),
            resolveHindiTypefaceChoice("System serif", kalam)
        )
    }

    @Test
    fun bundledKalamTypefaceRendersDevanagariWithHandwrittenOutputFace() {
        val kalam = Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = kalam
            textSize = 40f
            textLocale = Locale.forLanguageTag("hi-IN")
        }
        assertTrue("Kalam must contain a Devanagari consonant", paint.hasGlyph("क"))
        assertTrue("Kalam must contain and shape the क्ष conjunct", paint.hasGlyph("क्ष"))
        val config = NotebookFontConfig.withKalamForBothScripts(kalam)
        assertEquals("Kalam must be selected for Devanagari runs", kalam, config.devanagariTypeface)

        // Paint.hasGlyph("हिन्दी") treats a multi-codepoint shaped word like one
        // glyph-coverage probe and can reject valid OpenType shaping. Compare the
        // production renderer's actual raster output against Android sans-serif.
        val hindi = "हिन्दी विद्यालय प्रज्ञा दृष्टि स्वतंत्रता"
        val document = NotebookDocument(
            blocks = listOf(ParagraphBlock(hindi)),
            characterCount = hindi.length
        )
        val style = NotebookPageStyle.plain()
        val settings = NotebookPrintSettings(dpi = 150)
        val handwrittenPage = NotebookRenderer.render(document, config, style, settings).single()
        val systemPage = NotebookRenderer.render(
            document,
            NotebookFontConfig(
                Typeface.create("sans-serif", Typeface.NORMAL),
                Typeface.create("sans-serif", Typeface.NORMAL),
                "hi-IN"
            ),
            style,
            settings
        ).single()
        try {
            var changedPixels = 0
            difference@ for (y in 0 until handwrittenPage.height) {
                for (x in 0 until handwrittenPage.width) {
                    if (handwrittenPage.getPixel(x, y) != systemPage.getPixel(x, y)) {
                        changedPixels++
                        if (changedPixels >= 128) break@difference
                    }
                }
            }
            assertTrue(
                "Kalam must visibly affect the actual Devanagari output, not only the stored setting",
                changedPixels >= 128
            )
        } finally {
            handwrittenPage.recycle()
            systemPage.recycle()
        }
    }

    @Test
    fun selectedNotebookFontsOverrideImportedDocxFontFamilyMetadata() {
        val text = "हिन्दी Governance and Constitution"
        val documentWithoutSourceFont = NotebookDocument(
            blocks = listOf(ParagraphBlock(text)),
            characterCount = text.length
        )
        val documentWithSourceFont = NotebookDocument(
            blocks = listOf(
                ParagraphBlock(
                    text,
                    formats = listOf(TextFormatRange(
                        start = 0,
                        endExclusive = text.length,
                        fontFamily = "Noto Sans Devanagari"
                    ))
                )
            ),
            characterCount = text.length
        )
        val fonts = NotebookFontConfig.withKalamForBothScripts(
            Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        )
        val settings = NotebookPrintSettings(dpi = 150)
        val style = NotebookPageStyle.plain()
        val withoutMetadata = NotebookRenderer.render(documentWithoutSourceFont, fonts, style, settings).single()
        val withMetadata = NotebookRenderer.render(documentWithSourceFont, fonts, style, settings).single()
        try {
            assertIdentical(
                withoutMetadata,
                withMetadata
            )
        } finally {
            withoutMetadata.recycle()
            withMetadata.recycle()
        }
    }

    @Test
    fun singleWordUnderlineProducesVisibleRenderedInk() {
        val text = "This word is underlined."
        val start = text.indexOf("underlined")
        val unstyled = NotebookDocument(
            blocks = listOf(ParagraphBlock(text)),
            characterCount = text.length
        )
        val styled = NotebookDocument(
            blocks = listOf(ParagraphBlock(
                text,
                formats = listOf(TextFormatRange(start, start + "underlined".length, underline = true))
            )),
            characterCount = text.length
        )
        val fontConfig = NotebookFontConfig.withKalamForBothScripts(
            Typeface.createFromAsset(context.assets, "kalam_regular.ttf")
        )
        val settings = NotebookPrintSettings(dpi = 150)
        val pageStyle = NotebookPageStyle.plain()
        val plainPage = NotebookRenderer.render(unstyled, fontConfig, pageStyle, settings).single()
        val underlinedPage = NotebookRenderer.render(styled, fontConfig, pageStyle, settings).single()
        try {
            var changedPixels = 0
            difference@ for (y in 0 until plainPage.height) {
                for (x in 0 until plainPage.width) {
                    if (plainPage.getPixel(x, y) != underlinedPage.getPixel(x, y)) {
                        changedPixels++
                        if (changedPixels >= 100) break@difference
                    }
                }
            }
            assertTrue(
                "A single-underline formatting range must add visible pixels to the rendered page",
                changedPixels >= 100
            )
        } finally {
            plainPage.recycle()
            underlinedPage.recycle()
        }
    }
}
