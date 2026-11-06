package com.usagecontrol.core.rules

/** A normalized keyword and how many notifications mention it. */
data class KeywordCount(val keyword: String, val count: Int)

/**
 * Deterministic keyword extraction for keyword pages and the digest (R016).
 * Tokens are lowercased, stripped of surrounding punctuation, and dropped when they
 * are stopwords, purely numeric, or shorter than [MIN_LENGTH]. Counts are per
 * document (a word repeated in one notification counts once).
 */
object KeywordExtractor {

    const val MIN_LENGTH = 3
    const val MAX_LENGTH = 40

    /** Lowercase, trim non letter/digit edges; null when the token is not a usable keyword. */
    fun normalize(raw: String): String? {
        val t = raw.lowercase().trim { !it.isLetterOrDigit() }
        if (t.length < MIN_LENGTH || t.length > MAX_LENGTH) return null
        if (t.all { it.isDigit() }) return null
        if (t in STOPWORDS) return null
        return t
    }

    fun tokenize(vararg parts: String?): List<String> =
        parts.asSequence()
            .filterNotNull()
            .flatMap { it.split(SPLIT).asSequence() }
            .mapNotNull { normalize(it) }
            .toList()

    /** Distinct keywords of a single notification, in first-seen order. */
    fun keywordsOf(title: String?, text: String?): List<String> = tokenize(title, text).distinct()

    /**
     * Top [n] keywords across [docs] (title to text), by document count desc then
     * keyword asc for stable output. Keywords seen in fewer than [minCount] docs are dropped.
     */
    fun topKeywords(docs: List<Pair<String?, String?>>, n: Int, minCount: Int = 1): List<KeywordCount> {
        if (n <= 0) return emptyList()
        val counts = HashMap<String, Int>()
        for ((title, text) in docs) {
            for (k in keywordsOf(title, text)) counts[k] = (counts[k] ?: 0) + 1
        }
        return counts.entries
            .asSequence()
            .filter { it.value >= minCount }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(n)
            .map { KeywordCount(it.key, it.value) }
            .toList()
    }

    private val SPLIT = Regex("[\\s,;:!?()\\[\\]{}\"/|<>]+")

    val STOPWORDS: Set<String> = setOf(
        "the", "and", "for", "you", "your", "are", "was", "were", "with", "this", "that", "from",
        "have", "has", "had", "not", "but", "all", "any", "can", "our", "out", "new", "now", "get",
        "got", "just", "been", "will", "would", "could", "should", "into", "about", "more", "than",
        "then", "them", "they", "their", "there", "here", "what", "when", "where", "which", "who",
        "why", "how", "its", "it's", "let", "lets", "one", "also", "very", "some", "see", "via",
        "per", "off", "too", "yes", "hey", "him", "her", "his", "she", "may", "did", "does", "don't",
        "i'm", "you're", "we're", "we", "is", "in", "on", "at", "to", "of", "a", "an", "or", "be",
        "it", "my", "me", "so", "if", "no", "up", "by", "do", "go", "as",
        "message", "messages", "notification", "notifications", "sent", "new",
    )
}
