// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.acars

/** Text only. Server content cannot create links, HTML, or WebView scripts. */
internal data class ReadingSection(val title: String, val lines: List<Pair<String,String>>)

internal object AcarsReading {
    private val heading = Regex("""^(?:#{1,6}\s*(.+?)\s*#*|【([^】]+)】|\*\*([^*]+)\*\*)[：:]?$""")
    private val bullet = Regex("""^\s*(?:[-*+•·]|\d+[.、)])\s+""")
    private val pair = Regex("""^([^：:|]{1,22})\s*(?:：|:(?!\d{2}(?:\D|$)))\s*(.+)$""")
    private val number = Regex("""^[一二三四五六七八九十0-9]+[、.．]\s*""")
    private val sentenceBreak=Regex("""(?<=[。！？])(?=\S)""")
    private val tableDivider = Regex("""^:?-{2,}:?$""")
    private fun clean(s:String) = s.trim().replace("**","").replace("__","").replace("`","").trim()

    fun sections(answer:String):List<ReadingSection> {
        val out = mutableListOf<ReadingSection>()
        var title="摘要"
        val rows = mutableListOf<Pair<String,String>>()
        fun flush() {
            if (rows.isNotEmpty()) out.add(ReadingSection(title, rows.toList()))
            rows.clear()
        }
        // Also accept headings embedded in a single paragraph by a provider.
        val normalized = answer.take(12000).replace(Regex("""【([^】\n]{1,24})】"""),"\n【$1】\n")
        for (line in normalized.lineSequence()) {
            val raw = line.trim()
            if (raw.isEmpty() || raw.startsWith("```") || raw in setOf("---","***","___")) continue
            val header = heading.matchEntire(raw)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
            if (header!=null && header.length<=24 && !header.contains('：') && !header.contains(':')) {
                flush()
                title=clean(header).replaceFirst(number,"")
                continue
            }
            val text=clean(raw.replaceFirst(bullet,""))
            if(text.isEmpty())continue
            if('|' in text) {
                val cells=text.trim('|').split('|').map(::clean)
                if(cells.all{it.matches(tableDivider)}) continue
                if(cells.first().lowercase() in listOf("项目","字段","名称","参数","指标","field","item","parameter") &&
                    cells.getOrNull(1)?.lowercase() in listOf("值","数据","数值","内容","含义","译读","结果","value","description"))continue
                if(cells.size>=2){
                    rows.add(cells.first() to cells.drop(1).filter{it.isNotBlank()}.joinToString(" · "))
                    continue
                }
            }
            val parts=pair.matchEntire(text)
            if(parts!=null && !text.startsWith("http")) {
                rows.add(parts.groupValues[1].trim() to parts.groupValues[2].trim())
            } else {
                // Preserve the provider's wording, including unknown private fields.
                for (part in text.split(sentenceBreak)) {
                    if (part.isNotBlank()) rows.add("" to part)
                }
            }
        }
        flush()
        return out.ifEmpty { listOf(ReadingSection("原文",listOf("" to answer))) }
    }
}
