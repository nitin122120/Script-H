package com.projectd0x.notebook

import android.graphics.BitmapFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import org.xml.sax.InputSource
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object DocumentImport {
    private const val MAX_DOCX_ENTRIES = 2048
    private const val MAX_DOCX_ENTRY_BYTES = 16L * 1024L * 1024L
    private const val MAX_DOCX_TOTAL_BYTES = 64L * 1024L * 1024L
    private const val MAX_XML_PART_BYTES = 16 * 1024 * 1024
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val REL = "http://schemas.openxmlformats.org/package/2006/relationships"

    private data class ParsedParagraph(
        val block: ParagraphBlock,
        val imageIds: List<Pair<String, Pair<Int?, Int?>>>,
        val pageBreakBefore: Boolean = false,
        val pageBreakAfter: Boolean = false
    )

    fun readDocx(bytes: ByteArray): NotebookDocument {
        require(bytes.isNotEmpty()) { "The DOCX file is empty." }
        val entries = HashMap<String, ByteArray>()
        var totalUncompressedBytes = 0L
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    entryCount++
                    require(entryCount <= MAX_DOCX_ENTRIES) { "DOCX contains too many package entries." }
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var entryBytes = 0L
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        entryBytes += count
                        totalUncompressedBytes += count
                        require(entryBytes <= MAX_DOCX_ENTRY_BYTES) { "A DOCX package entry is too large." }
                        require(totalUncompressedBytes <= MAX_DOCX_TOTAL_BYTES) { "DOCX expands beyond the safe import limit." }
                        output.write(buffer, 0, count)
                    }
                    entries[entry.name] = output.toByteArray()
                }
                zip.closeEntry()
            }
        }
        val documentXml = entries["word/document.xml"] ?: error("DOCX document.xml not found")
        val relationships = parseRelationships(entries["word/_rels/document.xml.rels"])
        val xml = parseXml(documentXml)
        val body = xml.getElementsByTagNameNS(W, "body").item(0) as? Element
            ?: error("DOCX body is missing")
        val blocks = ArrayList<NotebookBlock>()
        var characterCount = 0

        fun resolveImage(relId: String, dimensions: Pair<Int?, Int?>): ImageBlock? {
            val target = relationships[relId] ?: return null
            val path = resolveWordTarget(target)
            val imageBytes = entries[path] ?: return null
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size) ?: return null
            return ImageBlock(bitmap, dimensions.first, dimensions.second)
        }

        for (child in childElements(body)) {
            when (child.localName) {
                "p" -> {
                    val parsed = parseParagraph(child)
                    if (parsed.pageBreakBefore) blocks.add(PageBreakBlock("paragraph-before"))
                    val block = parsed.block
                    if (block.text.isNotEmpty()) {
                        blocks.add(block)
                        characterCount += block.text.length
                    } else if (parsed.imageIds.isEmpty() && !parsed.pageBreakAfter && !parsed.pageBreakBefore) {
                        blocks.add(block)
                    }
                    for ((relId, dimensions) in parsed.imageIds) {
                        resolveImage(relId, dimensions)?.let { blocks.add(it) }
                    }
                    if (parsed.pageBreakAfter) blocks.add(PageBreakBlock("run-break"))
                }
                "tbl" -> {
                    val cellImages = LinkedHashMap<Pair<Int, Int>, ImageBlock>()
                    val cellStyles = LinkedHashMap<Pair<Int, Int>, TableCellStyle>()
                    val rows = childElements(child).filter { it.localName == "tr" }.mapIndexed { rowIndex, row ->
                        childElements(row).filter { it.localName == "tc" }.mapIndexed { columnIndex, cell ->
                            val parsedParagraphs = childElements(cell)
                                .filter { it.localName == "p" }
                                .map { parseParagraph(it) }
                            val cellText = parsedParagraphs.joinToString("\n") { it.block.text }
                            val cellFormats = ArrayList<TextFormatRange>()
                            var formatOffset = 0
                            parsedParagraphs.forEachIndexed { paragraphIndex, parsed ->
                                parsed.block.formats.forEach { format ->
                                    cellFormats.add(format.copy(
                                        start = format.start + formatOffset,
                                        endExclusive = format.endExclusive + formatOffset
                                    ))
                                }
                                formatOffset += parsed.block.text.length
                                if (paragraphIndex < parsedParagraphs.lastIndex) formatOffset += 1
                            }
                            val cellProperties = directChild(cell, "tcPr")
                            val shading = directChild(cellProperties, "shd")
                            val background = parseHexColor(shading?.getAttributeNS(W, "fill"))
                            val paragraphAlignments = parsedParagraphs.map { it.block.alignment }
                            val alignment = paragraphAlignments.firstOrNull() ?: TextAlignment.START
                            if (background != null || alignment != TextAlignment.START ||
                                cellFormats.isNotEmpty() || paragraphAlignments.distinct().size > 1
                            ) {
                                cellStyles[rowIndex to columnIndex] = TableCellStyle(
                                    background, alignment, cellFormats, paragraphAlignments
                                )
                            }
                            parsedParagraphs.asSequence()
                                .flatMap { it.imageIds.asSequence() }
                                .forEach { (relId, dimensions) ->
                                    if (cellImages[rowIndex to columnIndex] == null) {
                                        resolveImage(relId, dimensions)?.let {
                                            cellImages[rowIndex to columnIndex] = it
                                        }
                                    }
                                }
                            characterCount += cellText.length
                            cellText
                        }
                    }.filter { it.isNotEmpty() }
                    if (rows.isNotEmpty()) {
                        blocks.add(TableBlock(rows, cellImages = cellImages, cellStyles = cellStyles))
                    }
                }
            }
        }
        return NotebookDocument(blocks, characterCount)
    }

    fun readPlainText(raw: String): NotebookDocument {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.split('\n').map { ParagraphBlock(it) }
        return NotebookDocument(blocks, normalized.length)
    }

    fun readRtf(raw: String): NotebookDocument {
        val out = StringBuilder()
        val skipStack = ArrayDeque<Boolean>()
        val unicodeFallbackStack = ArrayDeque<Int>()
        var skipDestination = false
        var unicodeFallback = 1
        var fallbackChars = 0
        var i = 0

        fun emit(value: String) {
            if (!skipDestination && fallbackChars == 0) out.append(value)
        }

        while (i < raw.length) {
            val c = raw[i]
            when (c) {
                '{' -> {
                    skipStack.addLast(skipDestination)
                    unicodeFallbackStack.addLast(unicodeFallback)
                    i++
                }
                '}' -> {
                    if (skipStack.isNotEmpty()) skipDestination = skipStack.removeLast()
                    if (unicodeFallbackStack.isNotEmpty()) unicodeFallback = unicodeFallbackStack.removeLast()
                    i++
                }
                '\\' -> {
                    if (i + 1 >= raw.length) break
                    val next = raw[i + 1]
                    when {
                        next == '\\' || next == '{' || next == '}' -> {
                            if (fallbackChars > 0) fallbackChars-- else emit(next.toString())
                            i += 2
                        }
                        next == '*' -> {
                            skipDestination = true
                            i += 2
                        }
                        next == '\'' && i + 3 < raw.length -> {
                            val hex = raw.substring(i + 2, i + 4)
                            val value = hex.toIntOrNull(16)
                            if (fallbackChars > 0) fallbackChars--
                            else if (value != null) emit(String(byteArrayOf(value.toByte()), Charset.forName("windows-1252")))
                            i += 4
                        }
                        next.isLetter() -> {
                            var end = i + 1
                            while (end < raw.length && raw[end].isLetter()) end++
                            val word = raw.substring(i + 1, end).lowercase()
                            val numberStart = end
                            if (end < raw.length && (raw[end] == '-' || raw[end].isDigit())) {
                                end++
                                while (end < raw.length && raw[end].isDigit()) end++
                            }
                            val parameter = raw.substring(numberStart, end).toIntOrNull()
                            if (end < raw.length && raw[end] == ' ') end++
                            when (word) {
                                "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
                                "header", "headerl", "headerr", "footer", "footerl", "footerr",
                                "filetbl", "listtable", "listoverridetable", "generator", "xmlnstbl" ->
                                    skipDestination = true
                                "uc" -> unicodeFallback = (parameter ?: 1).coerceIn(0, 8)
                                "u" -> {
                                    val code = parameter ?: 0
                                    emit(if (code < 0) (code + 65536).toChar().toString() else code.toChar().toString())
                                    fallbackChars = unicodeFallback
                                }
                                "par", "line" -> emit("\n")
                                "tab" -> emit("\t")
                                "emdash" -> emit("—")
                                "endash" -> emit("–")
                                "bullet" -> emit("•")
                                "lquote" -> emit("‘")
                                "rquote" -> emit("’")
                                "ldblquote" -> emit("“")
                                "rdblquote" -> emit("”")
                                "bin" -> {
                                    val count = (parameter ?: 0).coerceAtLeast(0)
                                    i = (end + count).coerceAtMost(raw.length)
                                    continue
                                }
                            }
                            i = end
                        }
                        else -> {
                            val symbol = when (next) {
                                '~' -> " "
                                '-' -> "­"
                                '_' -> "‑"
                                else -> ""
                            }
                            if (fallbackChars > 0) fallbackChars-- else emit(symbol)
                            i += 2
                        }
                    }
                }
                '\n', '\r' -> i++
                else -> {
                    if (fallbackChars > 0) fallbackChars--
                    else if (!skipDestination && skipStack.isNotEmpty()) out.append(c)
                    i++
                }
            }
        }
        val normalized = out.toString().replace("\r\n", "\n").trim()
        return readPlainText(normalized)
    }

    private fun parseParagraph(p: Element): ParsedParagraph {
        val text = StringBuilder()
        val formats = ArrayList<TextFormatRange>()
        val pPr = directChild(p, "pPr")
        val style = directChild(pPr, "pStyle")?.getAttributeNS(W, "val").orEmpty().lowercase()
        val alignmentValue = directChild(pPr, "jc")?.getAttributeNS(W, "val").orEmpty()
        val alignment = when (alignmentValue) {
            "center" -> TextAlignment.CENTER
            "right", "end" -> TextAlignment.END
            "both", "distribute" -> TextAlignment.JUSTIFY
            else -> TextAlignment.START
        }
        val pageBreakBefore = directChild(pPr, "pageBreakBefore")?.let { isEnabled(it) } ?: false
        var pageBreakAfter = false

        fun visit(node: Element) {
            when (node.localName) {
                "r" -> {
                    val start = text.length
                    val rPr = directChild(node, "rPr")
                    val bold = isEnabled(directChild(rPr, "b"))
                    val italic = isEnabled(directChild(rPr, "i"))
                    val underlineElement = directChild(rPr, "u")
                    val underlineStyle = underlineElement?.let { element ->
                        val value = element.getAttributeNS(W, "val").trim().lowercase(Locale.ROOT)
                        if (value.isBlank()) "single" else value.takeUnless { it == "none" }
                    }
                    val underline = underlineStyle != null
                    val strike = isEnabled(directChild(rPr, "strike")) ||
                        isEnabled(directChild(rPr, "dstrike"))
                    val color = parseHexColor(directChild(rPr, "color")?.getAttributeNS(W, "val"))
                    val highlight = parseHighlightColor(directChild(rPr, "highlight")?.getAttributeNS(W, "val"))
                    val fonts = directChild(rPr, "rFonts")
                    val fontFamily = sequenceOf(
                        fonts?.getAttributeNS(W, "ascii"),
                        fonts?.getAttributeNS(W, "hAnsi"),
                        fonts?.getAttributeNS(W, "eastAsia")
                    ).firstOrNull { !it.isNullOrBlank() }
                    val fontSize = directChild(rPr, "sz")?.getAttributeNS(W, "val")
                        ?.toFloatOrNull()?.div(2f)

                    for (part in childElements(node)) {
                        when (part.localName) {
                            "t" -> text.append(part.textContent)
                            "tab" -> text.append('\t')
                            "br", "cr" -> {
                                if (part.localName == "br" &&
                                    part.getAttributeNS(W, "type").equals("page", ignoreCase = true)
                                ) {
                                    pageBreakAfter = true
                                } else {
                                    text.append('\n')
                                }
                            }
                            "noBreakHyphen" -> text.append('‑')
                            "softHyphen" -> text.append('\u00AD')
                        }
                    }
                    if (text.length > start && (
                        bold || italic || underline || strike || color != null ||
                        highlight != null || !fontFamily.isNullOrBlank() || fontSize != null
                    )) {
                        formats.add(
                            TextFormatRange(
                                start = start,
                                endExclusive = text.length,
                                bold = bold,
                                italic = italic,
                                underline = underline,
                                underlineStyle = underlineStyle,
                                strikethrough = strike,
                                textColor = color,
                                highlightColor = highlight,
                                fontFamily = fontFamily,
                                fontSizePt = fontSize
                            )
                        )
                    }
                }
                "hyperlink", "smartTag", "sdt", "sdtContent", "customXml", "ins", "del" ->
                    for (nested in childElements(node)) visit(nested)
            }
        }
        for (node in childElements(p)) if (node.localName != "pPr") visit(node)

        val role = when {
            style == "title" -> ParagraphRole.TITLE
            style.startsWith("heading") -> ParagraphRole.HEADING
            style.contains("listnumber") -> ParagraphRole.NUMBERED
            style.contains("listbullet") -> ParagraphRole.BULLET
            alignment == TextAlignment.CENTER && formats.any { it.italic } -> ParagraphRole.SUBTITLE
            else -> ParagraphRole.BODY
        }
        val listLevel = when {
            style.contains("listbullet") -> style.removePrefix("listbullet").toIntOrNull()?.minus(1) ?: 0
            style.contains("listnumber") -> style.removePrefix("listnumber").toIntOrNull()?.minus(1) ?: 0
            else -> 0
        }.coerceAtLeast(0).coerceAtMost(8)

        val images = ArrayList<Pair<String, Pair<Int?, Int?>>>()
        val blips = p.getElementsByTagNameNS(A, "blip")
        for (idx in 0 until blips.length) {
            val blip = blips.item(idx) as? Element ?: continue
            val relId = blip.getAttributeNS(R, "embed")
            if (relId.isBlank()) continue
            val extent = p.getElementsByTagNameNS(WP, "extent").item(idx) as? Element
            val width = extent?.getAttribute("cx")?.toLongOrNull()
                ?.let { (it / 914400.0 * 300.0).toInt() }
            val height = extent?.getAttribute("cy")?.toLongOrNull()
                ?.let { (it / 914400.0 * 300.0).toInt() }
            images.add(relId to (width to height))
        }
        return ParsedParagraph(
            block = ParagraphBlock(text.toString(), alignment, role, formats, listLevel),
            imageIds = images,
            pageBreakBefore = pageBreakBefore,
            pageBreakAfter = pageBreakAfter
        )
    }

    private fun parseHexColor(value: String?): Int? {
        val normalized = value?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("auto", ignoreCase = true)
        } ?: return null
        if (!normalized.matches(Regex("(?i)^[0-9a-f]{6}$"))) return null
        return runCatching {
            val red = normalized.substring(0, 2).toInt(16)
            val green = normalized.substring(2, 4).toInt(16)
            val blue = normalized.substring(4, 6).toInt(16)
            (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
        }.getOrNull()
    }

    private fun parseHighlightColor(value: String?): Int? = when (value?.trim()?.lowercase(Locale.ROOT)) {
        "yellow" -> 0xFFFFFF00.toInt()
        "brightgreen" -> 0xFF00FF00.toInt()
        "turquoise" -> 0xFF40E0D0.toInt()
        "cyan" -> 0xFF00FFFF.toInt()
        "pink" -> 0xFFFFC0CB.toInt()
        "magenta" -> 0xFFFF00FF.toInt()
        "blue" -> 0xFF0000FF.toInt()
        "red" -> 0xFFFF0000.toInt()
        "darkblue" -> 0xFF00008B.toInt()
        "darkcyan" -> 0xFF008B8B.toInt()
        "darkmagenta" -> 0xFF8B008B.toInt()
        "darkgreen" -> 0xFF006400.toInt()
        "darkred" -> 0xFF8B0000.toInt()
        "darkyellow" -> 0xFFB8860B.toInt()
        "darkgray" -> 0xFFA9A9A9.toInt()
        "lightgray" -> 0xFFD3D3D3.toInt()
        "teal" -> 0xFF008080.toInt()
        "green" -> 0xFF008000.toInt()
        "violet" -> 0xFFEE82EE.toInt()
        "gray25" -> 0xFFC0C0C0.toInt()
        "gray50" -> 0xFF808080.toInt()
        "black" -> 0xFF000000.toInt()
        "white" -> 0xFFFFFFFF.toInt()
        else -> null
    }

    private fun parseRelationships(bytes: ByteArray?): Map<String, String> {
        if (bytes == null) return emptyMap()
        val root = parseXml(bytes).documentElement
        val result = HashMap<String, String>()
        for (relation in childElements(root)) {
            if (relation.localName == "Relationship") {
                val id = relation.getAttribute("Id")
                val target = relation.getAttribute("Target")
                val targetMode = relation.getAttribute("TargetMode")
                // External relationships are deliberately ignored; imported images
                // must resolve to bytes inside the DOCX package.
                if (id.isNotBlank() && target.isNotBlank() &&
                    !targetMode.equals("External", ignoreCase = true) &&
                    !target.matches(Regex("^[A-Za-z][A-Za-z0-9+.-]*:.*"))
                ) {
                    result[id] = target
                }
            }
        }
        return result
    }

    private fun resolveWordTarget(target: String): String {
        val parts = ArrayList<String>()
        val full = if (target.startsWith("/")) target.drop(1) else "word/$target"
        for (part in full.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun parseXml(bytes: ByteArray): org.w3c.dom.Document {
        require(bytes.size <= MAX_XML_PART_BYTES) { "A DOCX XML part is too large." }

        // DOCX parts do not need a DTD. Reject it explicitly because Android's
        // Apache Harmony parser does not implement every JAXP security feature.
        val xmlText = String(bytes, Charsets.UTF_8)
        require(!xmlText.contains("<!DOCTYPE", ignoreCase = true)) {
            "DOCX XML with a DOCTYPE declaration is not supported."
        }

        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true

        // Treat optional JAXP hardening features as best-effort. Android versions
        // differ in which feature URIs their built-in parser accepts.
        runCatching {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        runCatching {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        }
        runCatching {
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        runCatching {
            factory.setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true)
        }
        runCatching { factory.isXIncludeAware = false }
        runCatching { factory.isExpandEntityReferences = false }

        val builder = factory.newDocumentBuilder()
        // This resolver is the final barrier on runtimes that do not support the
        // optional external-entity feature flags above.
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        return builder.parse(InputSource(ByteArrayInputStream(bytes)))
    }

    private fun childElements(element: Element?): List<Element> {
        if (element == null) return emptyList()
        val result = ArrayList<Element>()
        val nodes = element.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) result.add(node as Element)
        }
        return result
    }

    private fun directChild(element: Element?, localName: String): Element? =
        childElements(element).firstOrNull { it.localName == localName }

    private fun isEnabled(element: Element?): Boolean {
        if (element == null) return false
        val value = element.getAttributeNS(W, "val")
        return value != "0" && value != "false" && value != "off"
    }
}
