package com.tuananh.quickpdf.engine

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class TranscriptSegment(
    val t0Ms: Long,
    val t1Ms: Long,
    val text: String
)

/**
 * Pure-Kotlin OOXML (.docx) & Subtitle (.srt) / Plain Text (.txt) exporter.
 * Produces genuine Microsoft Word documents with clean Unicode Vietnamese typography,
 * styled headers, metadata summary, and optional timestamp tags.
 */
object DocxWriter {

    fun formatTimestamp(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hrs > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatSrtTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hrs = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1000L
        val millis = clamped % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hrs, mins, secs, millis)
    }

    fun formatPlainText(segments: List<TranscriptSegment>, includeTimestamps: Boolean): String {
        if (segments.isEmpty()) return ""
        return if (includeTimestamps) {
            segments.joinToString("\n\n") { seg ->
                "[${formatTimestamp(seg.t0Ms)} → ${formatTimestamp(seg.t1Ms)}] ${seg.text.trim()}"
            }
        } else {
            groupIntoParagraphs(segments).joinToString("\n\n")
        }
    }

    fun formatSrt(segments: List<TranscriptSegment>): String {
        val sb = StringBuilder()
        segments.forEachIndexed { idx, seg ->
            val endMs = if (seg.t1Ms > seg.t0Ms) seg.t1Ms else seg.t0Ms + 2000L
            sb.append(idx + 1).append('\n')
            sb.append(formatSrtTimestamp(seg.t0Ms))
                .append(" --> ")
                .append(formatSrtTimestamp(endMs))
                .append('\n')
            sb.append(seg.text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    /**
     * Groups contiguous short Whisper segments into natural readable paragraphs
     * (breaking on long pauses >= 2.2s or after ~4 sentences).
     */
    fun groupIntoParagraphs(segments: List<TranscriptSegment>): List<String> {
        if (segments.isEmpty()) return emptyList()
        val paragraphs = mutableListOf<String>()
        val cur = StringBuilder()
        var sentencesInPara = 0
        var prevEndMs = segments.first().t0Ms

        for (seg in segments) {
            val txt = seg.text.trim()
            if (txt.isEmpty()) continue
            val gapMs = seg.t0Ms - prevEndMs
            val shouldBreak = cur.isNotEmpty() && (gapMs >= 2200L || sentencesInPara >= 4 || cur.length >= 420)
            if (shouldBreak) {
                paragraphs.add(cur.toString().trim())
                cur.clear()
                sentencesInPara = 0
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(txt)
            if (txt.endsWith('.') || txt.endsWith('?') || txt.endsWith('!')) {
                sentencesInPara++
            }
            prevEndMs = seg.t1Ms
        }
        if (cur.isNotEmpty()) paragraphs.add(cur.toString().trim())
        return paragraphs
    }

    /**
     * Writes a complete valid .DOCX archive from the edited transcript text or structured segments.
     */
    fun writeDocx(
        title: String,
        sourceName: String,
        durationLabel: String,
        engineLabel: String,
        languageLabel: String,
        editedBodyText: String,
        outStream: OutputStream
    ) {
        val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        val wordCount = editedBodyText.trim().split(Regex("\\s+")).count { it.isNotBlank() }

        val documentXml = buildDocumentXml(
            title = title,
            metaLines = listOf(
                "Tệp nguồn: $sourceName   •   Thời lượng: $durationLabel",
                "Công cụ AI: $engineLabel   •   Ngôn ngữ: $languageLabel",
                "Ngày xuất: $dateStr   •   Số từ: $wordCount từ"
            ),
            bodyText = editedBodyText
        )

        ZipOutputStream(outStream).use { zip ->
            writeZipEntry(zip, "[Content_Types].xml", CONTENT_TYPES_XML)
            writeZipEntry(zip, "_rels/.rels", ROOT_RELS_XML)
            writeZipEntry(zip, "word/_rels/document.xml.rels", DOC_RELS_XML)
            writeZipEntry(zip, "word/styles.xml", STYLES_XML)
            writeZipEntry(zip, "word/document.xml", documentXml)
        }
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun buildDocumentXml(
        title: String,
        metaLines: List<String>,
        bodyText: String
    ): String {
        val sb = StringBuilder(8192)
        sb.append(
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
"""
        )

        // Document Title
        sb.append(
            """    <w:p>
      <w:pPr><w:spacing w:before="0" w:after="120"/></w:pPr>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:b/>
          <w:color w:val="0F172A"/>
          <w:sz w:val="34"/>
          <w:szCs w:val="34"/>
        </w:rPr>
        <w:t xml:space="preserve">${xmlEsc(title)}</w:t>
      </w:r>
    </w:p>
"""
        )

        // Metadata lines
        for (meta in metaLines) {
            sb.append(
                """    <w:p>
      <w:pPr><w:spacing w:before="0" w:after="40"/></w:pPr>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:color w:val="5B6678"/>
          <w:sz w:val="19"/>
          <w:szCs w:val="19"/>
        </w:rPr>
        <w:t xml:space="preserve">${xmlEsc(meta)}</w:t>
      </w:r>
    </w:p>
"""
            )
        }

        // Clean horizontal divider
        sb.append(
            """    <w:p>
      <w:pPr>
        <w:pBdr><w:bottom w:val="single" w:sz="8" w:space="6" w:color="D0D7E2"/></w:pBdr>
        <w:spacing w:before="60" w:after="200"/>
      </w:pPr>
    </w:p>
"""
        )

        // Body paragraphs (supports optional [MM:SS → MM:SS] highlighted timestamp prefix)
        val tsRegex = Regex("^(\\[[0-9:]+\\s*(?:→|->|-)\\s*[0-9:]+\\])\\s*(.*)$")
        val paragraphs = bodyText.replace("\r\n", "\n").split(Regex("\n{2,}"))
        for (rawPara in paragraphs) {
            val cleaned = rawPara.trim()
            if (cleaned.isEmpty()) continue
            val lines = cleaned.split('\n')

            sb.append("    <w:p>\n")
            sb.append("      <w:pPr><w:spacing w:before=\"0\" w:after=\"160\" w:line=\"300\" w:lineRule=\"auto\"/></w:pPr>\n")

            lines.forEachIndexed { lineIdx, line ->
                if (lineIdx > 0) {
                    sb.append("      <w:r><w:br/></w:r>\n")
                }
                val m = tsRegex.matchEntire(line.trim())
                if (m != null) {
                    val tag = m.groupValues[1]
                    val rest = m.groupValues[2]
                    sb.append(
                        """      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:b/>
          <w:color w:val="007AFF"/>
          <w:sz w:val="21"/>
          <w:szCs w:val="21"/>
        </w:rPr>
        <w:t xml:space="preserve">${xmlEsc(tag)} </w:t>
      </w:r>
"""
                    )
                    sb.append(
                        """      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:color w:val="111827"/>
          <w:sz w:val="23"/>
          <w:szCs w:val="23"/>
        </w:rPr>
        <w:t xml:space="preserve">${xmlEsc(rest)}</w:t>
      </w:r>
"""
                    )
                } else {
                    sb.append(
                        """      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:color w:val="111827"/>
          <w:sz w:val="23"/>
          <w:szCs w:val="23"/>
        </w:rPr>
        <w:t xml:space="preserve">${xmlEsc(line)}</w:t>
      </w:r>
"""
                    )
                }
            }
            sb.append("    </w:p>\n")
        }

        // Subtle Footer Credit
        sb.append(
            """    <w:p>
      <w:pPr>
        <w:pBdr><w:top w:val="single" w:sz="4" w:space="8" w:color="E2E8F0"/></w:pBdr>
        <w:spacing w:before="280" w:after="0"/>
      </w:pPr>
      <w:r>
        <w:rPr>
          <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
          <w:i/>
          <w:color w:val="8A94A6"/>
          <w:sz w:val="17"/>
          <w:szCs w:val="17"/>
        </w:rPr>
        <w:t xml:space="preserve">Chuyển đổi bằng QuickPDF Office • © 2026 Tuấn Anh</w:t>
      </w:r>
    </w:p>
    <w:sectPr>
      <w:pgSz w:w="11906" w:h="16838"/>
      <w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/>
    </w:sectPr>
  </w:body>
</w:document>"""
        )
        return sb.toString()
    }

    private fun xmlEsc(s: String): String = buildString(s.length + 16) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (ch.code >= 0x20 || ch == '\t') append(ch)
            }
        }
    }

    private const val CONTENT_TYPES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""

    private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    private const val DOC_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:docDefaults>
    <w:rPrDefault>
      <w:rPr>
        <w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>
        <w:sz w:val="23"/>
        <w:szCs w:val="23"/>
      </w:rPr>
    </w:rPrDefault>
  </w:docDefaults>
</w:styles>"""
}
