package com.tuananh.quickpdf.engine

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Offline Universal Office Document Parser -> Crisp Daylight Paper HTML5 for WebView.
 * Supports: DOCX, XLSX, PPTX, CSV, TXT, MD, JSON, XML, and legacy DOC/XLS/PPT fallback.
 */
object OfficeDocumentParser {

    fun parseToHtml(context: Context, uri: Uri, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return wrapDaylightHtml(fileName, "LỖI", "<div class='paper'><p>Không thể đọc tệp này.</p></div>")

        return try {
            when (ext) {
                "docx" -> parseDocx(fileName, bytes)
                "xlsx" -> parseXlsx(fileName, bytes)
                "pptx" -> parsePptx(fileName, bytes)
                "csv", "tsv" -> parseCsv(fileName, bytes, if (ext == "tsv") '\t' else ',')
                "txt", "md", "json", "xml", "log", "html" -> parsePlainText(fileName, ext.uppercase(), bytes)
                "doc", "xls", "ppt" -> parseLegacyBinary(fileName, ext.uppercase(), bytes)
                else -> {
                    if (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                        val entries = unzipEntries(bytes)
                        when {
                            entries.containsKey("word/document.xml") -> parseDocx(fileName, bytes)
                            entries.containsKey("xl/workbook.xml") -> parseXlsx(fileName, bytes)
                            entries.containsKey("ppt/presentation.xml") -> parsePptx(fileName, bytes)
                            else -> parsePlainText(fileName, "FILE", bytes)
                        }
                    } else {
                        parsePlainText(fileName, "TEXT", bytes)
                    }
                }
            }
        } catch (e: Exception) {
            wrapDaylightHtml(fileName, ext.uppercase(), "<div class='paper'><p>Lỗi đọc tệp: ${esc(e.message ?: "Không rõ")}</p></div>")
        }
    }

    /**
     * Extracts plain readable paragraphs from DOCX, XLSX, PPTX, CSV, TXT, or legacy files
     * for English -> Vietnamese document translation.
     */
    fun extractPlainParagraphs(context: Context, uri: Uri, fileName: String): List<String> {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return emptyList()
        val out = mutableListOf<String>()

        fun extractXmlText(xmlBytes: ByteArray, paraTag: String = "p", textTag: String = "t") {
            val p = newXmlParser(xmlBytes)
            var ev = p.eventType
            val cur = StringBuilder()
            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                if (ev == XmlPullParser.START_TAG) {
                    if (tag == paraTag) cur.setLength(0)
                    else if (tag == textTag) cur.append(p.nextText())
                } else if (ev == XmlPullParser.END_TAG && tag == paraTag) {
                    val s = cur.toString().trim()
                    if (s.isNotEmpty()) out.add(s)
                }
                ev = p.next()
            }
        }

        return try {
            when (ext) {
                "docx" -> {
                    val entries = unzipEntries(bytes)
                    entries["word/document.xml"]?.let { extractXmlText(it) }
                    out
                }
                "pptx" -> {
                    val entries = unzipEntries(bytes)
                    entries.keys.filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                        .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 999 }
                        .forEachIndexed { idx, key ->
                            out.add("Slide ${idx + 1}")
                            extractXmlText(entries[key]!!)
                        }
                    out
                }
                "xlsx" -> {
                    val entries = unzipEntries(bytes)
                    entries["xl/sharedStrings.xml"]?.let { extractXmlText(it, "si", "t") }
                    out
                }
                "doc", "xls", "ppt" -> {
                    extractAsciiRuns(bytes).lines().map { it.trim() }.filter { it.isNotEmpty() }
                }
                else -> bytes.toString(Charsets.UTF_8).lines().map { it.trim() }.filter { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun unzipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    zis.copyTo(out)
                    map[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun parseDocx(fileName: String, bytes: ByteArray): String {
        val entries = unzipEntries(bytes)
        val docXml = entries["word/document.xml"]
            ?: return wrapDaylightHtml(fileName, "WORD", "<div class='paper'><p>Không tìm thấy nội dung word/document.xml</p></div>")

        val relsMap = parseRels(entries["word/_rels/document.xml.rels"])
        val sb = StringBuilder("<div class='paper'>")

        val parser = newXmlParser(docXml)
        var event = parser.eventType
        var inTable = false
        var inParagraph = false
        var isBold = false
        var isItalic = false
        var pStyle = ""
        val paraBuf = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':') ?: ""
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "tbl" -> { inTable = true; sb.append("<div class='table-wrap'><table>") }
                    "tr" -> if (inTable) sb.append("<tr>")
                    "tc" -> if (inTable) sb.append("<td>")
                    "p" -> { inParagraph = true; pStyle = ""; paraBuf.setLength(0) }
                    "pStyle" -> pStyle = attrVal(parser, "val").lowercase()
                    "r" -> { isBold = false; isItalic = false }
                    "b" -> isBold = attrVal(parser, "val") != "0" && attrVal(parser, "val") != "false"
                    "i" -> isItalic = attrVal(parser, "val") != "0" && attrVal(parser, "val") != "false"
                    "br" -> paraBuf.append("<br/>")
                    "tab" -> paraBuf.append("&nbsp;&nbsp;&nbsp;&nbsp;")
                    "t" -> {
                        val txt = parser.nextText()
                        if (txt.isNotEmpty()) {
                            var chunk = esc(txt)
                            if (isBold) chunk = "<strong>$chunk</strong>"
                            if (isItalic) chunk = "<em>$chunk</em>"
                            paraBuf.append(chunk)
                        }
                    }
                    "blip" -> {
                        val rId = attrVal(parser, "embed")
                        val target = relsMap[rId]
                        if (target != null) {
                            val imgKey = "word/" + target.removePrefix("/")
                            val imgBytes = entries[imgKey]
                            if (imgBytes != null) {
                                val b64 = Base64.encodeToString(imgBytes, Base64.NO_WRAP)
                                val mime = if (imgKey.endsWith(".png", true)) "image/png" else "image/jpeg"
                                paraBuf.append("<img class='doc-img' src='data:$mime;base64,$b64'/>")
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (tag) {
                    "p" -> {
                        if (inParagraph) {
                            val content = paraBuf.toString()
                            if (content.isNotBlank()) {
                                when {
                                    pStyle.contains("heading1") || pStyle.contains("title") -> sb.append("<h1>$content</h1>")
                                    pStyle.contains("heading2") || pStyle.contains("subtitle") -> sb.append("<h2>$content</h2>")
                                    pStyle.contains("heading") -> sb.append("<h3>$content</h3>")
                                    else -> sb.append("<p>$content</p>")
                                }
                            }
                            inParagraph = false
                        }
                    }
                    "tc" -> if (inTable) sb.append("</td>")
                    "tr" -> if (inTable) sb.append("</tr>")
                    "tbl" -> { inTable = false; sb.append("</table></div>") }
                }
            }
            event = parser.next()
        }

        sb.append("</div>")
        return wrapDaylightHtml(fileName, "WORD • DOCX", sb.toString())
    }

    private fun parseXlsx(fileName: String, bytes: ByteArray): String {
        val entries = unzipEntries(bytes)
        val sharedStrings = mutableListOf<String>()
        entries["xl/sharedStrings.xml"]?.let { ssBytes ->
            val p = newXmlParser(ssBytes)
            var ev = p.eventType
            var inSi = false
            val cur = StringBuilder()
            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                if (ev == XmlPullParser.START_TAG) {
                    if (tag == "si") { inSi = true; cur.setLength(0) }
                    else if (tag == "t" && inSi) cur.append(p.nextText())
                } else if (ev == XmlPullParser.END_TAG && tag == "si") {
                    sharedStrings.add(cur.toString())
                    inSi = false
                }
                ev = p.next()
            }
        }

        val sheetKeys = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { it.removePrefix("xl/worksheets/sheet").removeSuffix(".xml").toIntOrNull() ?: 999 }

        if (sheetKeys.isEmpty()) {
            return wrapDaylightHtml(fileName, "EXCEL", "<div class='paper'><p>Không tìm thấy trang tính.</p></div>")
        }

        val tabsHtml = StringBuilder("<div class='sheet-tabs'>")
        val sheetsHtml = StringBuilder()

        sheetKeys.forEachIndexed { idx, key ->
            val active = if (idx == 0) "active" else ""
            tabsHtml.append("<button class='sheet-tab $active' onclick='showSheet($idx, this)'>Sheet ${idx + 1}</button>")
            sheetsHtml.append("<div class='sheet-pane $active' id='sheet-$idx'><div class='table-wrap'><table>")
            val p = newXmlParser(entries[key]!!)
            var ev = p.eventType
            var cellType = ""
            var inRow = false
            var rowNum = 0
            var rowCells = mutableListOf<String>()
            var curVal = ""

            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                when (ev) {
                    XmlPullParser.START_TAG -> when (tag) {
                        "row" -> { inRow = true; rowCells = mutableListOf() }
                        "c" -> { cellType = attrVal(p, "t"); curVal = "" }
                        "v" -> {
                            val raw = p.nextText()
                            curVal = if (cellType == "s") {
                                sharedStrings.getOrNull(raw.toIntOrNull() ?: -1) ?: raw
                            } else raw
                        }
                        "t" -> curVal += p.nextText()
                    }
                    XmlPullParser.END_TAG -> when (tag) {
                        "c" -> rowCells.add(curVal)
                        "row" -> if (inRow) {
                            if (rowCells.any { it.isNotBlank() }) {
                                sheetsHtml.append("<tr>")
                                val cellTag = if (rowNum == 0) "th" else "td"
                                rowCells.forEach { c -> sheetsHtml.append("<$cellTag>${esc(c)}</$cellTag>") }
                                sheetsHtml.append("</tr>")
                                rowNum++
                            }
                            inRow = false
                        }
                    }
                }
                ev = p.next()
            }
            sheetsHtml.append("</table></div></div>")
        }
        tabsHtml.append("</div>")

        val script = """
            <script>
            function showSheet(idx, btn) {
                document.querySelectorAll('.sheet-pane').forEach(el => el.classList.remove('active'));
                document.querySelectorAll('.sheet-tab').forEach(el => el.classList.remove('active'));
                document.getElementById('sheet-' + idx).classList.add('active');
                btn.classList.add('active');
            }
            </script>
        """.trimIndent()

        return wrapDaylightHtml(fileName, "EXCEL • XLSX", tabsHtml.toString() + sheetsHtml.toString() + script)
    }

    private fun parsePptx(fileName: String, bytes: ByteArray): String {
        val entries = unzipEntries(bytes)
        val slideKeys = entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 999 }

        if (slideKeys.isEmpty()) {
            return wrapDaylightHtml(fileName, "POWERPOINT", "<div class='paper'><p>Không tìm thấy slide nào.</p></div>")
        }

        val sb = StringBuilder()
        slideKeys.forEachIndexed { idx, key ->
            val slideNum = idx + 1
            val relsKey = "ppt/slides/_rels/" + key.substringAfterLast('/') + ".rels"
            val relsMap = parseRels(entries[relsKey])

            sb.append("<div class='slide-card'>")
            sb.append("<div class='slide-badge'>Slide $slideNum / ${slideKeys.size}</div>")

            val p = newXmlParser(entries[key]!!)
            var ev = p.eventType
            val paras = mutableListOf<String>()
            val curPara = StringBuilder()

            while (ev != XmlPullParser.END_DOCUMENT) {
                val tag = p.name?.substringAfter(':') ?: ""
                when (ev) {
                    XmlPullParser.START_TAG -> when (tag) {
                        "p" -> curPara.setLength(0)
                        "t" -> curPara.append(p.nextText())
                        "blip" -> {
                            val rId = attrVal(p, "embed")
                            val target = relsMap[rId]
                            if (target != null) {
                                val normalized = "ppt/" + target.removePrefix("../").removePrefix("/")
                                val imgBytes = entries[normalized]
                                if (imgBytes != null) {
                                    val b64 = Base64.encodeToString(imgBytes, Base64.NO_WRAP)
                                    val mime = if (normalized.endsWith(".png", true)) "image/png" else "image/jpeg"
                                    sb.append("<img class='slide-img' src='data:$mime;base64,$b64'/>")
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> if (tag == "p") {
                        val txt = curPara.toString().trim()
                        if (txt.isNotEmpty()) paras.add(txt)
                    }
                }
                ev = p.next()
            }

            paras.forEachIndexed { pIdx, text ->
                if (pIdx == 0) sb.append("<h2>${esc(text)}</h2>")
                else sb.append("<p>${esc(text)}</p>")
            }
            sb.append("</div>")
        }
        return wrapDaylightHtml(fileName, "POWERPOINT • PPTX", sb.toString())
    }

    private fun parseCsv(fileName: String, bytes: ByteArray, sep: Char): String {
        val text = bytes.toString(Charsets.UTF_8)
        val sb = StringBuilder("<div class='table-wrap'><table>")
        text.lines().filter { it.isNotBlank() }.take(500).forEachIndexed { idx, line ->
            sb.append("<tr>")
            line.split(sep).forEach { cell ->
                val tag = if (idx == 0) "th" else "td"
                sb.append("<$tag>${esc(cell.trim().trim('"'))}</$tag>")
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
        return wrapDaylightHtml(fileName, "BẢNG TÍNH • CSV", sb.toString())
    }

    private fun parsePlainText(fileName: String, badge: String, bytes: ByteArray): String {
        val text = bytes.toString(Charsets.UTF_8)
        return wrapDaylightHtml(fileName, badge, "<div class='paper'><pre class='code-box'>${esc(text)}</pre></div>")
    }

    private fun parseLegacyBinary(fileName: String, badge: String, bytes: ByteArray): String {
        val extracted = extractAsciiRuns(bytes)
        val body = if (extracted.isNotBlank()) {
            "<div class='paper'><p class='hint'>Định dạng Office cũ (97–2003):</p><pre class='code-box'>${esc(extracted.take(30000))}</pre></div>"
        } else {
            "<div class='paper'><p>Tệp định dạng nhị phân cũ ($badge).</p></div>"
        }
        return wrapDaylightHtml(fileName, "LEGACY $badge", body)
    }

    private fun extractAsciiRuns(bytes: ByteArray): String {
        val sb = StringBuilder()
        val run = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126 || c == 10 || c == 13) {
                run.append(c.toChar())
            } else {
                if (run.length >= 12) {
                    val s = run.toString().trim()
                    if (s.isNotEmpty() && !s.startsWith("Root Entry")) sb.append(s).append("\n")
                }
                run.setLength(0)
            }
        }
        return sb.toString()
    }

    private fun parseRels(xmlBytes: ByteArray?): Map<String, String> {
        if (xmlBytes == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        val p = newXmlParser(xmlBytes)
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && p.name?.substringAfter(':') == "Relationship") {
                val id = attrVal(p, "Id")
                val target = attrVal(p, "Target")
                if (id.isNotEmpty() && target.isNotEmpty()) map[id] = target
            }
            ev = p.next()
        }
        return map
    }

    private fun newXmlParser(bytes: ByteArray): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        return factory.newPullParser().apply { setInput(ByteArrayInputStream(bytes), "UTF-8") }
    }

    private fun attrVal(p: XmlPullParser, localName: String): String {
        for (i in 0 until p.attributeCount) {
            val name = p.getAttributeName(i)
            if (name == localName || name.endsWith(":$localName")) return p.getAttributeValue(i) ?: ""
        }
        return ""
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun wrapDaylightHtml(title: String, badge: String, body: String): String = """
        <!DOCTYPE html>
        <html lang="vi">
        <head>
        <meta charset="utf-8"/>
        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes"/>
        <style>
          * { box-sizing: border-box; }
          body {
            margin: 0; padding: 78px 14px 68px;
            background: #EEF2F7; color: #0F172A;
            font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI", Roboto, sans-serif;
            line-height: 1.65; font-size: 15.5px;
          }
          .doc-meta {
            display: flex; align-items: center; gap: 8px;
            margin: 0 4px 12px; color: #64748B; font-size: 12px;
          }
          .badge {
            font-size: 10.5px; font-weight: 700; letter-spacing: 0.5px;
            color: #007AFF; background: rgba(0,122,255,0.10);
            border-radius: 99px; padding: 3px 10px;
          }
          .paper, .slide-card {
            background: #FFFFFF;
            border-radius: 18px;
            box-shadow: 0 2px 14px rgba(15,23,42,0.06);
            padding: 20px 18px; margin-bottom: 14px;
          }
          .slide-badge {
            font-size: 11px; font-weight: 700; color: #64748B; margin-bottom: 10px;
            text-transform: uppercase; letter-spacing: 0.5px;
          }
          h1 { font-size: 21px; color: #0F172A; margin: 0 0 10px; line-height: 1.3; }
          h2 { font-size: 18px; color: #1E293B; margin: 12px 0 8px; }
          h3 { font-size: 15.5px; color: #334155; margin: 10px 0 6px; }
          p { margin: 0 0 11px; color: #1E293B; }
          .doc-img, .slide-img { max-width: 100%; height: auto; border-radius: 10px; margin: 10px 0; display: block; }
          .table-wrap { overflow-x: auto; border-radius: 14px; background: #FFFFFF; box-shadow: 0 2px 12px rgba(15,23,42,0.05); margin: 8px 0 14px; }
          table { border-collapse: collapse; width: 100%; font-size: 13.5px; }
          th, td { border: 1px solid #E2E8F0; padding: 9px 12px; text-align: left; white-space: nowrap; }
          th { background: #F8FAFC; color: #0F172A; font-weight: 700; }
          .sheet-tabs { display: flex; gap: 8px; overflow-x: auto; margin-bottom: 10px; padding: 2px 0; }
          .sheet-tab {
            background: #FFFFFF; color: #475569; border: 1px solid #E2E8F0;
            border-radius: 99px; padding: 7px 14px; font-size: 13px; font-weight: 600;
          }
          .sheet-tab.active { background: #007AFF; color: #FFFFFF; border-color: #007AFF; }
          .sheet-pane { display: none; }
          .sheet-pane.active { display: block; }
          .code-box {
            margin: 0; white-space: pre-wrap; word-break: break-word;
            font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 13.5px; color: #1E293B;
          }
          .bilingual-block { border-bottom: 1px solid #F1F5F9; padding-bottom: 12px; margin-bottom: 12px; }
          .src-en { font-size: 13.5px; color: #64748B; margin-bottom: 5px; }
          .dst-vi { font-size: 15.5px; color: #0F172A; font-weight: 500; }
          .hint { font-size: 13px; color: #64748B; }
        </style>
        </head>
        <body>
          <div class="doc-meta">
            <span class="badge">${esc(badge)}</span>
            <span>${esc(title)}</span>
          </div>
          $body
        </body>
        </html>
    """.trimIndent()
}
