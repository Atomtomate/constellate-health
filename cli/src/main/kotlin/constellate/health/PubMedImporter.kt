package constellate.health

import constellate.framework.Importer
import constellate.framework.NotFound
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val SITE = "https://pubmed.ncbi.nlm.nih.gov/"
private val STUDY_PAGE = Regex("""https?://pubmed\.ncbi\.nlm\.nih\.gov/(\d{1,9})/?(?:\?.*)?""")
private val SEARCH_PAGE = Regex("""https?://pubmed\.ncbi\.nlm\.nih\.gov/?\?(.*)""")

/** The search page's own parameters that change only how it shows, not what it finds. */
private val SHOWING = setOf("sort", "sort_order", "size", "page", "format", "show_snippets")

/** PubMed's days are those of its home, US Eastern. */
private val PUBMED_ZONE = ZoneId.of("America/New_York")
private val DAY = DateTimeFormatter.ofPattern("yyyy/MM/dd")

/**
 * Brings studies from PubMed: one by its page, or every study a search finds, by the search's page
 * as PubMed's site writes it.
 */
class PubMedImporter(
    private val pubMed: PubMed,
    private val today: () -> LocalDate = { LocalDate.now(PUBMED_ZONE) },
    /** The most records PubMed lists for one search. */
    private val limit: Int = LIMIT,
) : Importer<Study>(), Narrows {

    override fun accepts(uri: String): Boolean = STUDY_PAGE.matches(uri) || termOf(uri) != null

    override fun import(uri: String): Flow<Study> = flow {
        val pmid = STUDY_PAGE.matchEntire(uri)?.groupValues?.get(1)
        if (pmid != null) {
            emit(studiesIn(pubMed.fetch(listOf(pmid))).singleOrNull { it.pmid == pmid } ?: throw NotFound(uri))
            return@flow
        }
        val term = requireNotNull(termOf(uri)) { "Not a PubMed search or study: $uri" }
        for (part in parts(term)) {
            // A record withdrawn between the search and the fetch shows as a shortfall: the part is
            // asked again once, and what came twice comes equal.
            val came = fetchAll(part)
            if (came < 0) check(fetchAll(part) >= 0) { "PubMed gave fewer records than it listed for a search, twice" }
        }
    }

    /** Fetches every record of [term], which matches at most [limit]; their number, or -1 if short. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<Study>.fetchAll(term: String): Int {
        val listing = pubMed.search(term)
        var from = 0
        var came = 0
        while (from < listing.count) {
            val page = studiesIn(pubMed.fetch(listing, from, PAGE))
            page.forEach { emit(it) }
            came += page.size
            if (page.isEmpty()) break
            from += PAGE
        }
        return if (came >= listing.count) came else -1
    }

    /**
     * [term], split by the day PubMed took each record in, into parts of at most [limit] records:
     * PubMed lists no more than that for one search.
     */
    private suspend fun parts(term: String): List<String> {
        if (pubMed.count(term) <= limit) return listOf(term)
        val parts = mutableListOf<String>()
        suspend fun split(from: LocalDate, until: LocalDate) {
            val part = "($term) AND (\"${DAY.format(from)}\"[edat] : \"${DAY.format(until)}\"[edat])"
            val count = pubMed.count(part)
            when {
                count == 0 -> Unit
                count <= limit -> parts += part
                from == until -> error("PubMed took in more than $limit records of one search on $from")
                else -> {
                    val middle = from.plusDays(ChronoUnit.DAYS.between(from, until) / 2)
                    split(from, middle)
                    split(middle.plusDays(1), until)
                }
            }
        }
        split(EARLIEST, today().plusDays(1))
        return parts
    }

    /**
     * The search narrowed to what PubMed took in or revised from two days before [time] on. The
     * revision date also moves when a study is retracted or corrected, however old it is.
     */
    override fun since(uri: String, time: Instant): String? {
        val term = termOf(uri) ?: return null
        val day = DAY.format(time.atZone(PUBMED_ZONE).toLocalDate().minusDays(MARGIN_DAYS))
        return searchPage("($term) AND ((\"$day\"[edat] : \"3000\"[edat]) OR (\"$day\"[lr] : \"3000\"[lr]))")
    }

    companion object {
        const val LIMIT = 9_999
        const val PAGE = 200
        private const val MARGIN_DAYS = 2L
        private val EARLIEST = LocalDate.of(1700, 1, 1)

        /** The search page of [term], as PubMed's site writes it. */
        fun searchPage(term: String): String = "$SITE?term=" + URLEncoder.encode(term, Charsets.UTF_8)

        /**
         * The term of a PubMed search page, or null if [uri] is none. A page with the site's side
         * filters is none: they are not part of the term, so the term is to say all of it.
         */
        fun termOf(uri: String): String? {
            val query = SEARCH_PAGE.matchEntire(uri)?.groupValues?.get(1) ?: return null
            val params = query.split("&").filter { it.isNotEmpty() }.map { param ->
                val (key, value) = (param.split("=", limit = 2) + "").let { it[0] to it[1] }
                URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
            }
            if (params.any { (key, _) -> key != "term" && key !in SHOWING }) return null
            return params.singleOrNull { it.first == "term" }?.second?.trim()?.ifEmpty { null }
        }
    }
}
