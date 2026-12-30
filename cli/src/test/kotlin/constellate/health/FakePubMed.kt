package constellate.health

import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter

// Every record here is invented: nothing of the owner's goes into this repository.

/** A record the fake PubMed holds: entered on [entered], last revised on [revised]. */
data class Record(
    val pmid: String,
    val title: String = "A study of Inventium $pmid",
    val entered: LocalDate = LocalDate.of(2026, 1, 1),
    val revised: LocalDate = entered,
    val types: List<String> = listOf("Journal Article"),
    val mesh: List<String> = emptyList(),
    val abstract: String? = "Inventium was given to invented people.",
    val doi: String? = "10.0000/INVENT.$pmid",
    val pmcid: String? = null,
)

/**
 * Answers like NCBI's E-utilities for a few records. It knows the date ranges [PubMedImporter]
 * writes: a range on the entry date that splits a search, and the entry-or-revision range of
 * `since`. Everything else in a term matches every record.
 */
class FakePubMed(var records: List<Record>) : Http {
    val asked = mutableListOf<String>()

    /** Statuses to answer with, one per request, before answering normally. */
    val failures = ArrayDeque<Int>()

    /** The body of those failed answers. */
    var failureBody = "busy"

    /** Requests that fail before any answer, as a lost connection does. */
    var unreachable = 0

    /** PMIDs that a search lists but a fetch leaves out. */
    var withheld = emptySet<String>()

    private val listings = mutableMapOf<String, List<Record>>()

    fun pubMed(apiKey: String? = null) = PubMed(this, apiKey = apiKey, pause = {})

    override suspend fun get(url: String): Answer {
        asked += url
        if (unreachable > 0) {
            unreachable--
            throw java.io.IOException()
        }
        failures.removeFirstOrNull()?.let { return Answer(it, failureBody) }
        val uri = URI(url)
        val params = uri.rawQuery.split("&").associate {
            val (k, v) = it.split("=", limit = 2)
            k to URLDecoder.decode(v, Charsets.UTF_8)
        }
        return when (uri.path.substringAfterLast('/')) {
            "esearch.fcgi" -> {
                val found = matching(params.getValue("term"))
                val env = "env-${listings.size}"
                listings[env] = found
                val count = "<Count>${found.size}</Count>"
                Answer(200, "<eSearchResult>$count<QueryKey>1</QueryKey><WebEnv>$env</WebEnv></eSearchResult>")
            }
            "efetch.fcgi" -> {
                val chosen = params["id"]?.split(",")?.let { ids -> records.filter { it.pmid in ids } }
                    ?: listings.getValue(params.getValue("WebEnv")).drop(params.getValue("retstart").toInt())
                        .take(params.getValue("retmax").toInt())
                Answer(200, articles(chosen.filter { it.pmid !in withheld }))
            }
            else -> Answer(404, "no such tool")
        }
    }

    private fun matching(term: String): List<Record> {
        val ranges = RANGE.findAll(term)
            .map { Triple(it.groupValues[2], day(it.groupValues[1]), it.groupValues[3]) }
            .toList()
        val since = ranges.filter { it.third == "3000" }
        val split = ranges.filter { it.third != "3000" }
        return records.filter { r ->
            val sinceOk = since.isEmpty() ||
                since.any { (field, from, _) -> (if (field == "lr") r.revised else r.entered) >= from }
            val splitOk = split.all { (_, from, until) -> r.entered in from..day(until) }
            sinceOk && splitOk
        }
    }

    companion object {
        private val RANGE = Regex(""""([0-9/]+)"\[(edat|lr)] : "([0-9/]+)"\[\2]""")
        private val DAY = DateTimeFormatter.ofPattern("yyyy/MM/dd")

        private fun day(text: String): LocalDate =
            if (text == "3000") LocalDate.of(3000, 1, 1) else LocalDate.parse(text, DAY)

        fun articles(records: List<Record>): String = buildString {
            append("<?xml version=\"1.0\" ?>\n")
            append("<!DOCTYPE PubmedArticleSet PUBLIC \"-//NLM//DTD PubMedArticle, 1st January 2025//EN\" ")
            append("\"https://dtd.nlm.nih.gov/ncbi/pubmed/out/pubmed_250101.dtd\">\n<PubmedArticleSet>")
            records.forEach { r ->
                append("<PubmedArticle><MedlineCitation Status=\"MEDLINE\"><PMID Version=\"1\">${r.pmid}</PMID>")
                append("<DateRevised><Year>${r.revised.year}</Year></DateRevised>")
                append("<Article><Journal><JournalIssue><PubDate>")
                append("<Year>${r.entered.year}</Year><Month>Jan</Month></PubDate></JournalIssue>")
                append("<Title>Journal of Invented Results</Title></Journal><ArticleTitle>${r.title}</ArticleTitle>")
                r.abstract?.let { append("<Abstract><AbstractText>$it</AbstractText></Abstract>") }
                append("<PublicationTypeList>")
                r.types.forEach { append("<PublicationType>$it</PublicationType>") }
                append("</PublicationTypeList></Article>")
                if (r.mesh.isNotEmpty()) {
                    append("<MeshHeadingList>")
                    r.mesh.forEach { append("<MeshHeading><DescriptorName>$it</DescriptorName></MeshHeading>") }
                    append("</MeshHeadingList>")
                }
                append("</MedlineCitation><PubmedData><ArticleIdList>")
                append("<ArticleId IdType=\"pubmed\">${r.pmid}</ArticleId>")
                r.doi?.let { append("<ArticleId IdType=\"doi\">$it</ArticleId>") }
                r.pmcid?.let { append("<ArticleId IdType=\"pmc\">$it</ArticleId>") }
                append("</ArticleIdList></PubmedData></PubmedArticle>")
            }
            append("</PubmedArticleSet>")
        }
    }
}
