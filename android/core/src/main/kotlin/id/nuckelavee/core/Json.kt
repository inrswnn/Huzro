package id.nuckelavee.core

private fun q(s: String) = buildString {
    append('"')
    for (c in s) when (c) {
        '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
        else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
    }
    append('"')
}

/** Serializer JSON kecil: null, String, Boolean, Number, Enum, Map, Iterable. */
fun toJson(v: Any?): String = when (v) {
    null -> "null"
    is String -> q(v)
    is Boolean -> v.toString()
    is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    is Number -> v.toString()
    is Enum<*> -> q(v.name)
    is Map<*, *> -> v.entries.joinToString(",", "{", "}") { q(it.key.toString()) + ":" + toJson(it.value) }
    is Iterable<*> -> v.joinToString(",", "[", "]") { toJson(it) }
    else -> q(v.toString())
}
