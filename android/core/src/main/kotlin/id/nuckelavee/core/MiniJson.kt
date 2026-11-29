package id.nuckelavee.core

/** Parser JSON kecil (tanpa dependensi) untuk keluaran model. Hasil: Map/List/String/Double/Boolean/null. */
object MiniJson {
    fun parse(raw: String): Any? {
        val s = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = s.indexOfFirst { it == '{' || it == '[' }
        require(start >= 0) { "No JSON" }
        val p = P(s, start)
        return p.value()
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(raw: String): Map<String, Any?> = parse(raw) as? Map<String, Any?> ?: error("Not a JSON object")

    private class P(val s: String, var i: Int) {
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws(); require(i < s.length) { "Truncated JSON" }
            return when (val c = s[i]) {
                '{' -> { i++; val m = LinkedHashMap<String, Any?>(); ws()
                    if (s[i] == '}') { i++; return m }
                    while (true) { ws(); val k = str(); ws(); expect(':'); m[k] = value(); ws()
                        if (s[i] == ',') { i++; continue }; expect('}'); break }
                    m }
                '[' -> { i++; val l = ArrayList<Any?>(); ws()
                    if (s[i] == ']') { i++; return l }
                    while (true) { l += value(); ws(); if (s[i] == ',') { i++; continue }; expect(']'); break }
                    l }
                '"' -> str()
                't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                else -> { require(c == '-' || c.isDigit()) { "Unexpected character '$c'" }
                    val st = i; i++
                    while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
                    s.substring(st, i).toDouble() }
            }
        }
        fun expect(c: Char) { require(i < s.length && s[i] == c) { "Expected '$c' at $i" }; i++ }
        fun lit(w: String, v: Any?): Any? { require(s.startsWith(w, i)) { "Bad literal" }; i += w.length; return v }
        fun str(): String {
            expect('"'); val sb = StringBuilder()
            while (true) {
                require(i < s.length) { "Truncated string" }
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> { val e = s[i++]
                        when (e) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e) } }
                    else -> sb.append(c)
                }
            }
        }
    }
}
