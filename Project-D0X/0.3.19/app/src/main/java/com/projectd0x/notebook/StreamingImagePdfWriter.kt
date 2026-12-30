package com.projectd0x.notebook

import android.graphics.Bitmap
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Minimal image-page PDF writer. Unlike Android PdfDocument, it serializes each
 * page image into the destination stream immediately; only small xref offsets
 * and page references remain in memory. This bounds retained PDF page memory.
 *
 * Pages are rasterized at the requested output DPI by NotebookRenderer. JPEG
 * quality 98 is used for high-resolution print output, keeping memory bounded
 * without retaining PdfDocument's native page buffers.
 */
internal class StreamingImagePdfWriter(
    private val output: OutputStream,
    private val pageWidthPoints: Int,
    private val pageHeightPoints: Int,
    private val jpegQuality: Int = 98
) {
    private var bytesWritten = 0L
    private var pageCount = 0
    private val offsets = ArrayList<Long>().apply {
        add(0L) // object 0 is the required free xref entry
        add(-1L) // catalog object 1, written at finish
        add(-1L) // pages object 2, written at finish
    }
    private val pageObjectIds = ArrayList<Int>()

    private inner class CountingPageOutputStream : OutputStream() {
        var pageBytes: Long = 0L
            private set

        override fun write(value: Int) {
            output.write(value)
            bytesWritten++
            pageBytes++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            output.write(buffer, offset, length)
            bytesWritten += length
            pageBytes += length
        }

        override fun flush() = output.flush()
    }

    init {
        require(pageWidthPoints > 0 && pageHeightPoints > 0)
        require(jpegQuality in 90..100)
        writeBytes("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n".toByteArray(StandardCharsets.ISO_8859_1))
    }

    fun addPage(bitmap: Bitmap, sourcePageIndex: Int) {
        check(!bitmap.isRecycled) { "Cannot serialize a recycled page bitmap." }
        require(sourcePageIndex > 0)

        val pageObjectId = 3 + pageCount * 4
        val imageObjectId = pageObjectId + 1
        val contentObjectId = pageObjectId + 2
        val imageLengthObjectId = pageObjectId + 3
        val pageStream = CountingPageOutputStream()
        val started = System.nanoTime()

        // PDF permits an indirect stream length. This allows Bitmap.compress()
        // to write directly to the destination instead of retaining a complete
        // compressed JPEG ByteArray in the Java heap.
        beginObject(imageObjectId)
        writeAscii(
            "<< /Type /XObject /Subtype /Image /Width ${bitmap.width} /Height ${bitmap.height} " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode " +
                "/Length $imageLengthObjectId 0 R >>\nstream\n"
        )
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, pageStream)) {
            "JPEG compression failed for page $sourcePageIndex."
        }
        check(pageStream.pageBytes > 0L) { "Page $sourcePageIndex produced an empty image stream." }
        writeAscii("\nendstream\nendobj\n")
        writeObject(imageLengthObjectId, pageStream.pageBytes.toString())

        val contentBytes =
            "q\n$pageWidthPoints 0 0 $pageHeightPoints 0 0 cm\n/Im0 Do\nQ\n"
                .toByteArray(StandardCharsets.US_ASCII)
        writeStreamObject(contentObjectId, "", contentBytes.size) {
            writeBytes(contentBytes)
        }

        writeObject(
            pageObjectId,
            "<< /Type /Page /Parent 2 0 R " +
                "/MediaBox [0 0 $pageWidthPoints $pageHeightPoints] " +
                "/Resources << /XObject << /Im0 $imageObjectId 0 R >> >> " +
                "/Contents $contentObjectId 0 R >>"
        )

        pageObjectIds.add(pageObjectId)
        pageCount++
        D0xDiagnostics.record(
            "PDF_PAGE_COMPRESSED_AND_WRITTEN",
            "sourcePageIndex" to sourcePageIndex,
            "outputPageIndex" to pageCount,
            "widthPx" to bitmap.width,
            "heightPx" to bitmap.height,
            "sourceAllocationBytes" to bitmap.allocationByteCount,
            "compressedImageBytes" to pageStream.pageBytes,
            "jpegQuality" to jpegQuality,
            "compressionElapsedMs" to ((System.nanoTime() - started) / 1_000_000L),
            "writerRetainsPageBitmap" to false,
            "writerBuffersCompressedImage" to false
        )
    }

    fun finish(): Int {
        check(pageCount > 0) { "Cannot finish a PDF without pages." }
        val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
        writeObject(2, "<< /Type /Pages /Kids [$kids] /Count $pageCount >>")
        writeObject(1, "<< /Type /Catalog /Pages 2 0 R >>")

        val xrefOffset = bytesWritten
        val objectCount = offsets.size
        writeAscii("xref\n0 $objectCount\n")
        writeAscii("0000000000 65535 f \n")
        for (objectId in 1 until objectCount) {
            val offset = offsets[objectId]
            check(offset >= 0L) { "PDF object $objectId was not written." }
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
        }
        writeAscii(
            "trailer\n<< /Size $objectCount /Root 1 0 R >>\n" +
                "startxref\n$xrefOffset\n%%EOF\n"
        )
        output.flush()
        D0xDiagnostics.record(
            "PDF_STREAMING_WRITER_FINISHED",
            "pageCount" to pageCount,
            "objectCount" to (objectCount - 1),
            "fileBytes" to bytesWritten,
            "xrefOffset" to xrefOffset,
            "retainedPdfPageBitmaps" to 0
        )
        return pageCount
    }

    private inline fun writeStreamObject(
        objectId: Int,
        dictionaryEntries: String,
        length: Int,
        writeStream: () -> Unit
    ) {
        beginObject(objectId)
        writeAscii("<< $dictionaryEntries /Length $length >>\nstream\n")
        writeStream()
        writeAscii("\nendstream\nendobj\n")
    }

    private fun writeObject(objectId: Int, body: String) {
        beginObject(objectId)
        writeAscii(body)
        writeAscii("\nendobj\n")
    }

    private fun beginObject(objectId: Int) {
        while (offsets.size <= objectId) offsets.add(-1L)
        check(offsets[objectId] == -1L) { "PDF object $objectId was written twice." }
        offsets[objectId] = bytesWritten
        writeAscii("$objectId 0 obj\n")
    }

    private fun writeAscii(value: String) =
        writeBytes(value.toByteArray(StandardCharsets.US_ASCII))

    private fun writeBytes(value: ByteArray) {
        output.write(value)
        bytesWritten += value.size
    }
}
