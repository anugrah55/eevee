package io.github.anugrah55.agent

import java.text.Normalizer

/** Fuzzy name matching for apps and contacts, tolerant of small speech and typing mistakes. */
object Match {
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("""\p{M}+"""), "").lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** 0 means no match and 100 means the same name. */
    fun score(wanted: String, name: String): Int {
        val a = fold(wanted)
        val b = fold(name)
        if (a.isEmpty() || b.isEmpty()) return 0
        if (a == b) return 100
        if (a.replace(" ", "") == b.replace(" ", "")) return 97
        val aw = a.split(' ')
        val bw = b.split(' ')
        if (bw.containsAll(aw)) return 90 - (bw.size - aw.size).coerceAtMost(8)
        if (b.startsWith(a) && a.length >= 3) return 80
        if (aw.containsAll(bw) && b.length >= 3) return 76
        val allowed = when {
            a.length >= 8 -> 2
            a.length >= 4 -> 1
            else -> 0
        }
        val off = distance(a, b)
        return if (off <= allowed) 74 - off * 4 else 0
    }

    fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) {
                next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            row = next
        }
        return row[b.length]
    }
}
