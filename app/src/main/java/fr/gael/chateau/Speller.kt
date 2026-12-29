package fr.gael.chateau

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/** Correcteur français embarqué : tout se passe sur le téléphone. [words] va du plus au moins fréquent. */
class Speller(words: List<String>) {
    class Guess(val word: String, val cost: Double, val rank: Int, val completion: Boolean) {
        val score = cost + 0.32 * ln(rank + 20.0) + if (completion) 0.9 else 0.0
    }

    private val list = words
    private val rank = HashMap<String, Int>(words.size * 2)
    private val byFlat = HashMap<String, MutableList<Int>>(words.size * 2)
    private val sorted: List<String>

    init {
        words.forEachIndexed { i, w ->
            rank.putIfAbsent(w, i)
            byFlat.getOrPut(bare(w)) { ArrayList(1) }.add(i)
        }
        sorted = byFlat.keys.sorted()
    }

    fun knows(word: String) = word.lowercase(Locale.FRENCH) in rank

    /** Les meilleures propositions, de la plus à la moins probable, sans le mot lui-même. */
    fun guesses(typed: String): List<Guess> {
        val lower = typed.lowercase(Locale.FRENCH)
        val flat = bare(lower)
        if (flat.isEmpty() || flat.length > 24) return emptyList()
        val found = HashMap<String, Guess>()
        fun add(word: String, cost: Double, rank: Int, completion: Boolean = false) {
            if (word == lower) return
            val g = Guess(word, cost, rank, completion)
            val old = found[word]
            if (old == null || g.score < old.score) found[word] = g
        }
        fun look(key: String, cost: Double) = byFlat[key]?.forEach { add(list[it], cost, it) }

        SHORT[flat]?.let { add(it, -1.0, 0) }
        look(flat, 0.0)

        // Apostrophe oubliée : « lheure », « jadore ».
        if (lower !in rank && flat.length >= 4 && flat[0] in "cdjlmnst" && flat[1] in "aeiouyh") {
            byFlat[flat.substring(1)]?.firstOrNull()?.takeIf { it < 6_000 }?.let { add("${lower[0]}'${list[it]}", 0.6, it) }
        }

        if (flat.length >= 3) {
            val b = StringBuilder(flat)
            for (i in flat.indices) {
                b.deleteCharAt(i)
                look(b.toString(), if (i > 0 && flat[i] == flat[i - 1]) 0.7 else 1.1)
                b.insert(i, flat[i])
                if (i + 1 < flat.length && flat[i] != flat[i + 1]) {
                    look(flat.substring(0, i) + flat[i + 1] + flat[i] + flat.substring(i + 2), 0.8)
                }
                for (c in 'a'..'z') if (c != flat[i]) {
                    b.setCharAt(i, c)
                    look(b.toString(), if (near(c, flat[i])) 0.8 else 1.5)
                }
                b.setCharAt(i, flat[i])
            }
            for (i in 0..flat.length) for (c in 'a'..'z') {
                look(flat.substring(0, i) + c + flat.substring(i), if (i > 0 && c == flat[i - 1]) 0.7 else 1.0)
            }
        }

        // Fin de mot : « bonj » donne « bonjour ».
        if (flat.length >= 2) {
            var i = sorted.binarySearch(flat).let { if (it < 0) -it - 1 else it + 1 }
            val best = ArrayList<Int>()
            while (i < sorted.size && sorted[i].startsWith(flat)) best += byFlat.getValue(sorted[i++])
            best.sort()
            best.take(4).forEach { add(list[it], 0.0, it, completion = true) }
        }
        return found.values.sortedBy { it.score }
    }

    /** La correction à appliquer d'office, ou null dans le doute. */
    fun fix(typed: String): String? {
        if (typed.length < 2 || typed.any { !it.isLetter() && it != '-' }) return null
        if (typed.drop(1).any { it.isUpperCase() }) return null
        if (knows(typed)) return null
        val g = guesses(typed).firstOrNull { !it.completion } ?: return null
        val sure = when {
            g.cost <= 0.0 -> true
            typed.length <= 2 -> false
            typed.length == 3 -> g.rank < 400 && g.cost <= 0.8
            typed.length == 4 -> g.rank < 4_000 && g.cost <= 1.1
            else -> g.rank < 25_000
        }
        return if (sure) likeCase(typed, g.word) else null
    }

    companion object {
        /** Reprend la majuscule de départ. */
        fun likeCase(typed: String, word: String) =
            if (typed.firstOrNull()?.isUpperCase() == true) word.replaceFirstChar { it.uppercase(Locale.FRENCH) } else word

        fun bare(s: String): String =
            Normalizer.normalize(s.replace("œ", "oe").replace("æ", "ae"), Normalizer.Form.NFD).filter { it.code !in 0x300..0x36F }

        private val ROWS = listOf("azertyuiop", "qsdfghjklm", "wxcvbn")
        private val SPOT = HashMap<Char, Pair<Int, Double>>().apply {
            ROWS.forEachIndexed { r, row -> row.forEachIndexed { i, c -> put(c, r to if (r == 2) i + 1.5 else i.toDouble()) } }
        }

        private fun near(a: Char, b: Char): Boolean {
            val p = SPOT[a] ?: return false
            val q = SPOT[b] ?: return false
            return Math.abs(p.first - q.first) <= 1 && Math.abs(p.second - q.second) <= 1.0
        }

        private val SHORT = mapOf(
            "jai" to "j'ai", "cest" to "c'est", "cetait" to "c'était", "jetais" to "j'étais", "jaime" to "j'aime",
            "daccord" to "d'accord", "quil" to "qu'il", "quils" to "qu'ils", "quon" to "qu'on", "jarrive" to "j'arrive",
            "javais" to "j'avais", "jaurais" to "j'aurais", "jaurai" to "j'aurai", "dabord" to "d'abord",
            "aujourdhui" to "aujourd'hui", "jespere" to "j'espère",
        )
    }
}
