package com.usagecontrol.feature.notifications.archive

import com.usagecontrol.core.model.Lane
import com.usagecontrol.core.rules.ArchiveFilter
import com.usagecontrol.core.rules.BreakthroughKeywords
import com.usagecontrol.core.rules.KeywordExtractor

/** Keyword chips shown under an archive row: its first [n] distinct keywords. */
internal fun rowKeywords(title: String?, text: String?, n: Int = ROW_KEYWORDS): List<String> =
    if (n <= 0) emptyList() else KeywordExtractor.keywordsOf(title, text).take(n)

internal const val ROW_KEYWORDS = 3

/** The keyword a page is about: the extractor's normal form, or null when it is not a usable keyword. */
internal fun pageKeyword(raw: String?): String? = raw?.let(KeywordExtractor::normalize)

/**
 * LIKE prefilter for a keyword page: its longest piece between LIKE wildcards, so a keyword
 * such as "build_42" still narrows the query instead of matching nothing once "_" is stripped.
 */
internal fun keywordSqlTerm(keyword: String): String? =
    sqlTerm(ArchiveFilter(keyword.replace('%', ' ').replace('_', ' ')))

/** True when [keyword] is one of the row's extracted keywords (whole-token, not substring). */
internal fun mentionsKeyword(title: String?, text: String?, keyword: String): Boolean =
    keyword in KeywordExtractor.keywordsOf(title, text)

/** A lane as offered by "Make breakthrough for lane…", with whether it already has the keyword. */
data class LaneBreakthroughUi(val lane: Lane, val hasKeyword: Boolean)

internal fun laneBreakthroughs(lanes: List<Lane>, keyword: String): List<LaneBreakthroughUi> =
    lanes.map { LaneBreakthroughUi(it, BreakthroughKeywords.contains(it.breakthroughsJson, keyword)) }
