package com.projectd0x.notebook

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DocumentImportTest {
    private fun docx(documentXml: String): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(documentXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    @Test
    fun importsParagraphsAndSimpleTableInDocumentOrder() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>हिन्दी paragraph</w:t></w:r></w:p>
                <w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Cell A</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Cell B</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
                <w:sectPr/>
              </w:body>
            </w:document>""".trimIndent()

        val document = DocumentImport.readDocx(docx(xml))
        assertEquals(3, document.blocks.size)
        assertEquals("हिन्दी paragraph", (document.blocks[0] as ParagraphBlock).text)
        assertEquals("Second paragraph", (document.blocks[1] as ParagraphBlock).text)
        assertEquals(
            listOf(listOf("Cell A", "Cell B")),
            (document.blocks[2] as TableBlock).rows
        )
        assertEquals(
            "हिन्दी paragraph".length + "Second paragraph".length + "Cell A".length + "Cell B".length,
            document.characterCount
        )
    }

    @Test
    fun rejectsDoctypeWithoutDependingOnParserFeatureSupport() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE w:document [<!ENTITY test "blocked">]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:p><w:r><w:t>&test;</w:t></w:r></w:p></w:body>
            </w:document>""".trimIndent()

        try {
            DocumentImport.readDocx(docx(xml))
            fail("DOCTYPE must be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("DOCTYPE"))
        }
    }

    @Test
    fun devanagariRunsStayWholeAcrossMatrasAndConjuncts() {
        val text = "हिन्दी Hindi क्षत्रिय English"
        val ranges = findDevanagariRanges(text)
        assertEquals(
            listOf("हिन्दी", "क्षत्रिय"),
            ranges.map { text.substring(it.start, it.endExclusive) }
        )
    }

    @Test
    fun devanagariRunUsesUtf16OffsetsCorrectlyAroundSupplementaryCharacters() {
        val text = "A 😀 हिन्दी B"
        val ranges = findDevanagariRanges(text)
        assertEquals(1, ranges.size)
        assertEquals("हिन्दी", text.substring(ranges.single().start, ranges.single().endExclusive))
    }

    @Test
    fun importsParagraphAlignmentAndRichRunFormatting() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr>
                  <w:r><w:rPr><w:b/><w:u w:val="single"/><w:strike/>
                    <w:color w:val="FF0000"/><w:highlight w:val="yellow"/>
                    <w:rFonts w:ascii="Arial" w:hAnsi="Arial"/><w:sz w:val="28"/>
                  </w:rPr><w:t>formatted text</w:t></w:r>
                </w:p>
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr><w:r><w:t>justified text</w:t></w:r></w:p>
              </w:body>
            </w:document>""".trimIndent()
        val document = DocumentImport.readDocx(docx(xml))
        val formatted = document.blocks[0] as ParagraphBlock
        assertEquals(TextAlignment.END, formatted.alignment)
        val run = formatted.formats.single()
        assertTrue(run.bold)
        assertTrue(run.underline)
        assertTrue(run.strikethrough)
        assertEquals(0xFFFF0000.toInt(), run.textColor)
        assertEquals(0xFFFFFF00.toInt(), run.highlightColor)
        assertEquals("Arial", run.fontFamily)
        assertEquals(14f, run.fontSizePt!!, 0.01f)
        assertEquals(TextAlignment.JUSTIFY, (document.blocks[1] as ParagraphBlock).alignment)
    }

    @Test
    fun importsUnderlineVariantsAndWordHighlightEnums() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:r><w:rPr><w:u w:val="double"/></w:rPr><w:t>double</w:t></w:r>
                  <w:r><w:rPr><w:u w:val="dotted"/></w:rPr><w:t>dotted</w:t></w:r>
                  <w:r><w:rPr><w:u w:val="none"/></w:rPr><w:t>plain</w:t></w:r>
                  <w:r><w:rPr><w:highlight w:val="cyan"/></w:rPr><w:t>cyan</w:t></w:r>
                  <w:r><w:rPr><w:highlight w:val="darkCyan"/></w:rPr><w:t>dark</w:t></w:r>
                </w:p>
              </w:body>
            </w:document>""".trimIndent()
        val paragraph = DocumentImport.readDocx(docx(xml)).blocks.single() as ParagraphBlock
        assertEquals(4, paragraph.formats.size)
        assertEquals("double", paragraph.formats[0].underlineStyle)
        assertEquals("dotted", paragraph.formats[1].underlineStyle)
        assertEquals(0xFF00FFFF.toInt(), paragraph.formats[2].highlightColor)
        assertEquals(0xFF008B8B.toInt(), paragraph.formats[3].highlightColor)
        assertTrue(paragraph.formats[2].underline.not())
        assertTrue(paragraph.formats[3].underline.not())
    }

    @Test
    fun importsNamedBulletAndNumberStylesWithNestedLevel() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="ListBullet"/></w:pPr><w:r><w:t>bullet</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="ListBullet2"/></w:pPr><w:r><w:t>nested</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="ListNumber"/></w:pPr><w:r><w:t>number</w:t></w:r></w:p>
              </w:body>
            </w:document>""".trimIndent()
        val document = DocumentImport.readDocx(docx(xml))
        val bullet = document.blocks[0] as ParagraphBlock
        val nested = document.blocks[1] as ParagraphBlock
        val number = document.blocks[2] as ParagraphBlock
        assertEquals(ParagraphRole.BULLET, bullet.role)
        assertEquals(0, bullet.listLevel)
        assertEquals(ParagraphRole.BULLET, nested.role)
        assertEquals(1, nested.listLevel)
        assertEquals(ParagraphRole.NUMBERED, number.role)
    }

    @Test
    fun preservesExplicitPageBreakAsDocumentBlock() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>before</w:t></w:r></w:p>
                <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                <w:p><w:r><w:t>after</w:t></w:r></w:p>
              </w:body>
            </w:document>""".trimIndent()
        val document = DocumentImport.readDocx(docx(xml))
        assertEquals("before", (document.blocks[0] as ParagraphBlock).text)
        assertTrue(document.blocks[1] is PageBreakBlock)
        assertEquals("after", (document.blocks[2] as ParagraphBlock).text)
    }

    @Test
    fun importsTableCellShadingAlignmentAndRunFormatting() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:tbl><w:tr>
                <w:tc>
                  <w:tcPr><w:shd w:fill="4472C4"/></w:tcPr>
                  <w:p><w:pPr><w:jc w:val="center"/></w:pPr>
                    <w:r><w:rPr><w:b/><w:color w:val="FFFFFF"/></w:rPr><w:t>Header</w:t></w:r>
                  </w:p>
                </w:tc>
                <w:tc>
                  <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>Right cell</w:t></w:r></w:p>
                </w:tc>
              </w:tr></w:tbl></w:body>
            </w:document>""".trimIndent()
        val table = DocumentImport.readDocx(docx(xml)).blocks.single() as TableBlock
        val header = table.cellStyles[0 to 0]!!
        assertEquals(0xFF4472C4.toInt(), header.backgroundColor)
        assertEquals(TextAlignment.CENTER, header.alignment)
        assertTrue(header.formats.single().bold)
        assertEquals(0xFFFFFFFF.toInt(), header.formats.single().textColor)
        assertEquals(TextAlignment.END, table.cellStyles[0 to 1]!!.alignment)
    }

    @Test
    fun importsDifferentParagraphAlignmentsInsideOneTableCell() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body><w:tbl><w:tr><w:tc>
                <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>Centered</w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>Right aligned</w:t></w:r></w:p>
              </w:tc></w:tr></w:tbl></w:body>
            </w:document>""".trimIndent()
        val table = DocumentImport.readDocx(docx(xml)).blocks.single() as TableBlock
        assertEquals(
            listOf(TextAlignment.CENTER, TextAlignment.END),
            table.cellStyles[0 to 0]!!.paragraphAlignments
        )
    }

    @Test
    fun plainTextImportNormalizesLineEndings() {
        val document = DocumentImport.readPlainText("one\r\ntwo\rthree")
        assertEquals(listOf("one", "two", "three"), document.blocks.map { (it as ParagraphBlock).text })
        assertEquals("one\ntwo\nthree".length, document.characterCount)
    }
}
