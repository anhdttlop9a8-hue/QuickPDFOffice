package com.tuananh.quickpdf.engine

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale

enum class PaperMode(val label: String) {
    A4_PORTRAIT("A4 dọc"),
    A4_LANDSCAPE("A4 ngang"),
    FIT_IMAGE("Khớp ảnh")
}

data class PdfPageImage(
    val jpegBytes: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    val paperMode: PaperMode = PaperMode.A4_PORTRAIT
)

/**
 * Lightweight, standards-compliant %PDF-1.5 writer supporting direct DCTDecode JPEG streams
 * and optional RC4-128 password encryption.
 */
object PdfWriter {

    fun write(
        pages: List<PdfPageImage>,
        output: OutputStream,
        crypto: PdfCrypto? = null
    ) {
        require(pages.isNotEmpty()) { "Cần ít nhất 1 trang để tạo PDF" }

        val buf = ByteArrayOutputStream()
        fun writeAscii(s: String) = buf.write(s.toByteArray(Charsets.ISO_8859_1))

        writeAscii("%PDF-1.5\n%\u00E2\u00E3\u00CF\u00D3\n")

        val offsets = mutableListOf<Long>()
        val pageObjNums = mutableListOf<Int>()

        // Object 1: Catalog
        offsets.add(buf.size().toLong())
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        // Reserve Object 2: Pages (written at end or pre-calculated)
        // We pre-calculate object numbers:
        // Obj 1: Catalog
        // Obj 2: Pages
        // For page i (0-based):
        //   imgObj = 3 + i * 3
        //   contentObj = 4 + i * 3
        //   pageObj = 5 + i * 3
        for (i in pages.indices) {
            pageObjNums.add(5 + i * 3)
        }

        offsets.add(buf.size().toLong())
        val kidsStr = pageObjNums.joinToString(" ") { "$it 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kidsStr] /Count ${pages.size} >>\nendobj\n")

        pages.forEachIndexed { i, page ->
            val imgObj = 3 + i * 3
            val contentObj = 4 + i * 3
            val pageObj = 5 + i * 3

            val (pageW, pageH, drawX, drawY, drawW, drawH) = computePageBox(
                page.widthPx, page.heightPx, page.paperMode
            )

            // Image XObject
            val imgStream = crypto?.encryptObject(imgObj, 0, page.jpegBytes) ?: page.jpegBytes
            offsets.add(buf.size().toLong())
            writeAscii(
                "$imgObj 0 obj\n" +
                    "<< /Type /XObject /Subtype /Image /Width ${page.widthPx} /Height ${page.heightPx} " +
                    "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${imgStream.size} >>\n" +
                    "stream\n"
            )
            buf.write(imgStream)
            writeAscii("\nendstream\nendobj\n")

            // Content stream
            val contentRaw = String.format(
                Locale.US,
                "q\n%.2f 0 0 %.2f %.2f %.2f cm\n/Im0 Do\nQ\n",
                drawW, drawH, drawX, drawY
            ).toByteArray(Charsets.ISO_8859_1)
            val contentStream = crypto?.encryptObject(contentObj, 0, contentRaw) ?: contentRaw

            offsets.add(buf.size().toLong())
            writeAscii(
                "$contentObj 0 obj\n<< /Length ${contentStream.size} >>\nstream\n"
            )
            buf.write(contentStream)
            writeAscii("\nendstream\nendobj\n")

            // Page object
            offsets.add(buf.size().toLong())
            writeAscii(
                String.format(
                    Locale.US,
                    "$pageObj 0 obj\n" +
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.2f %.2f] " +
                        "/Resources << /XObject << /Im0 $imgObj 0 R >> /ProcSet [/PDF /ImageC] >> " +
                        "/Contents $contentObj 0 R >>\nendobj\n",
                    pageW, pageH
                )
            )
        }

        // Optional Encrypt object
        val encryptObjNum = if (crypto != null) {
            val num = 3 + pages.size * 3
            offsets.add(buf.size().toLong())
            writeAscii(
                "$num 0 obj\n" +
                    "<< /Filter /Standard /V 2 /R 3 /Length 128 " +
                    "/P ${crypto.permissions} " +
                    "/O <${crypto.toHex(crypto.oValue)}> " +
                    "/U <${crypto.toHex(crypto.uValue)}> >>\nendobj\n"
            )
            num
        } else null

        val xrefOffset = buf.size().toLong()
        val totalObjs = offsets.size + 1
        writeAscii("xref\n0 $totalObjs\n")
        writeAscii("0000000000 65535 f \n")
        for (off in offsets) {
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", off))
        }

        writeAscii("trailer\n<< /Size $totalObjs /Root 1 0 R ")
        if (crypto != null && encryptObjNum != null) {
            val idHex = crypto.toHex(crypto.fileId)
            writeAscii("/Encrypt $encryptObjNum 0 R /ID [<$idHex> <$idHex>] ")
        }
        writeAscii(">>\nstartxref\n$xrefOffset\n%%EOF\n")

        output.write(buf.toByteArray())
        output.flush()
    }

    private data class Box(
        val pageW: Float,
        val pageH: Float,
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float
    )

    private fun computePageBox(imgW: Int, imgH: Int, mode: PaperMode): Box {
        val w = imgW.coerceAtLeast(1).toFloat()
        val h = imgH.coerceAtLeast(1).toFloat()
        return when (mode) {
            PaperMode.FIT_IMAGE -> {
                val scale = 72f / 150f
                val pw = (w * scale).coerceIn(144f, 1440f)
                val ph = pw * (h / w)
                Box(pw, ph, 0f, 0f, pw, ph)
            }
            PaperMode.A4_PORTRAIT -> fitInPage(595.28f, 841.89f, w, h, 24f)
            PaperMode.A4_LANDSCAPE -> fitInPage(841.89f, 595.28f, w, h, 24f)
        }
    }

    private fun fitInPage(pageW: Float, pageH: Float, imgW: Float, imgH: Float, margin: Float): Box {
        val availW = pageW - margin * 2
        val availH = pageH - margin * 2
        val scale = minOf(availW / imgW, availH / imgH)
        val dw = imgW * scale
        val dh = imgH * scale
        val dx = (pageW - dw) / 2f
        val dy = (pageH - dh) / 2f
        return Box(pageW, pageH, dx, dy, dw, dh)
    }
}
