package com.projectd0x.notebook

import android.graphics.Bitmap

enum class TextAlignment { START, CENTER, END, JUSTIFY }
enum class ParagraphRole { BODY, TITLE, SUBTITLE, HEADING, NUMBERED, BULLET }

data class TextFormatRange(
    val start: Int,
    val endExclusive: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val underlineStyle: String? = null,
    val strikethrough: Boolean = false,
    val textColor: Int? = null,
    val highlightColor: Int? = null,
    val fontFamily: String? = null,
    val fontSizePt: Float? = null
)

data class NotebookDocument(val blocks: List<NotebookBlock>, val characterCount: Int)
sealed class NotebookBlock

data class ParagraphBlock(
    val text: String,
    val alignment: TextAlignment = TextAlignment.START,
    val role: ParagraphRole = ParagraphRole.BODY,
    val formats: List<TextFormatRange> = emptyList(),
    val listLevel: Int = 0
) : NotebookBlock()

data class TableCellStyle(
    val backgroundColor: Int? = null,
    val alignment: TextAlignment = TextAlignment.START,
    val formats: List<TextFormatRange> = emptyList(),
    val paragraphAlignments: List<TextAlignment> = emptyList()
)

data class TableBlock(
    val rows: List<List<String>>,
    val headerRows: Int = 1,
    val cellImages: Map<Pair<Int, Int>, ImageBlock> = emptyMap(),
    val cellStyles: Map<Pair<Int, Int>, TableCellStyle> = emptyMap()
) : NotebookBlock()

data class ImageBlock(
    val bitmap: Bitmap,
    val requestedWidthPx: Int? = null,
    val requestedHeightPx: Int? = null
) : NotebookBlock()

data class PageBreakBlock(val source: String = "docx") : NotebookBlock()
