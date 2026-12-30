package constellate.health

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element

/** An answer over HTTP: its status and its body. */
class Answer(val status: Int, val body: String)

/** Asks over HTTP. Handed to [PubMed], so tests can answer in its place. */
fun interface Http {
    suspend fun get(url: String): Answer
}

/** [Http] by the JDK's own client. */
class JdkHttp(private val timeout: Duration = Duration.ofSeconds(60)) : Http {
    private val client = HttpClient.newBuilder()
        .connectTimeout(timeout)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    override suspend fun get(url: String): Answer = withContext(Dispatchers.IO) {
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        Answer(response.statusCode(), response.body())
    }
}

/** A search PubMed keeps on its history server, so its results can be fetched in pages. */
class Listing(val count: Int, val webEnv: String, val queryKey: String)

/**
 * NCBI's E-utilities for PubMed: searches and records. It keeps NCBI's pace (three requests a
 * second, ten with an API key) and tries a busy or failed request again a few times.
 */
class PubMed(
    private val http: Http,
    private val apiKey: String? = null,
    private val base: String = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils",
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val pace = Mutex()
    private var last = 0L
    private val gap = if (apiKey == null) 350L else 110L

    /** How many records match [term]. */
    suspend fun count(term: String): Int = esearch(term, history = false).count

    /** Searches [term] and keeps the result on the history server. */
    suspend fun search(term: String): Listing = esearch(term, history = true)

    /** The records [from] the [listing], at most [size], as PubMed's XML. */
    suspend fun fetch(listing: Listing, from: Int, size: Int): String =
        ask(
            "efetch.fcgi",
            "WebEnv" to listing.webEnv,
            "query_key" to listing.queryKey,
            "retstart" to from.toString(),
            "retmax" to size.toString(),
            "retmode" to "xml",
        )

    /** The records with these PMIDs, as PubMed's XML. */
    suspend fun fetch(pmids: List<String>): String =
        ask("efetch.fcgi", "id" to pmids.joinToString(","), "retmode" to "xml")

    private suspend fun esearch(term: String, history: Boolean): Listing {
        val params = mutableListOf("term" to term, "retmax" to "0")
        if (history) params += "usehistory" to "y"
        val doc = parseXml(ask("esearch.fcgi", *params.toTypedArray()))
        val root = doc.documentElement
        root.child("ERROR")?.let { throw IOException("PubMed refused the search: ${it.textContent.trim()}") }
        val count = root.child("Count")?.textContent?.trim()?.toIntOrNull()
            ?: throw IOException("PubMed's answer to a search has no count")
        fun text(name: String) = root.child(name)?.textContent?.trim().orEmpty()
        return Listing(count, text("WebEnv"), text("QueryKey"))
    }

    private suspend fun ask(tool: String, vararg params: Pair<String, String>): String {
        val all = listOf("db" to "pubmed", *params, "tool" to "constellate-health") +
            listOfNotNull(apiKey?.let { "api_key" to it })
        val url = "$base/$tool?" + all.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        var failure: Exception? = null
        for (attempt in 0 until TRIES) {
            if (attempt > 0) pause(1000L shl (attempt - 1))
            val answer = try {
                paced { http.get(url) }
            } catch (e: IOException) {
                // The JDK's own failures often have no message; the URL is not named, it holds the key.
                failure = IOException("PubMed could not be reached (${e.message ?: e.javaClass.simpleName})", e)
                continue
            }
            when {
                answer.status == 200 -> return answer.body
                answer.status == 429 || answer.status >= 500 ->
                    failure = IOException("PubMed answered ${answer.status}")
                // NCBI repeats a rejected API key in its answer, so the answer is never passed on.
                answer.body.contains("API key", ignoreCase = true) ->
                    throw IOException("NCBI refused the API key in NCBI_API_KEY (answer ${answer.status})")
                else -> throw IOException("PubMed answered ${answer.status} to $tool")
            }
        }
        throw failure ?: IOException("PubMed did not answer")
    }

    private suspend fun <T> paced(block: suspend () -> T): T = pace.withLock {
        val wait = last + gap - System.currentTimeMillis()
        if (wait > 0) pause(wait)
        try {
            block()
        } finally {
            last = System.currentTimeMillis()
        }
    }

    private companion object {
        const val TRIES = 4
    }
}

/** PubMed's XML, read without fetching its DTD or any outside entity. */
fun parseXml(text: String): Document {
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isExpandEntityReferences = false
        isNamespaceAware = false
    }
    return factory.newDocumentBuilder().parse(text.byteInputStream())
}

internal fun Element.children(name: String): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == name }
}

internal fun Element.child(name: String): Element? = children(name).firstOrNull()

internal fun Element.path(vararg names: String): Element? =
    names.fold(this as Element?) { at, name -> at?.child(name) }

/** The studies in a PubmedArticleSet, in its order. Book chapters are taken too, with less. */
fun studiesIn(xml: String): List<Study> {
    val root = parseXml(xml).documentElement
    if (root.tagName != "PubmedArticleSet") {
        val said = root.textContent.trim().take(200)
        throw IOException("PubMed answered with ${root.tagName} instead of records: $said")
    }
    return root.children("PubmedArticle").map(::article) + root.children("PubmedBookArticle").map(::book)
}

private fun Element.text(): String = textContent.replace(Regex("\\s+"), " ").trim()

private fun article(e: Element): Study {
    val citation = requireNotNull(e.child("MedlineCitation")) { "A PubMed article without its citation" }
    val pmid = requireNotNull(citation.child("PMID")) { "A PubMed article without a PMID" }.text()
    val article = citation.child("Article")
    val abstract = article?.child("Abstract")?.children("AbstractText")?.joinToString("\n\n") { part ->
        val label = part.getAttribute("Label")
        if (label.isEmpty()) part.text() else "$label: ${part.text()}"
    }
    return Study(
        uri = Study.page(pmid),
        pmid = pmid,
        doi = doi(e.path("PubmedData", "ArticleIdList")) ?: article?.children("ELocationID")
            ?.firstOrNull { it.getAttribute("EIdType") == "doi" }?.text()?.lowercase(),
        title = article?.child("ArticleTitle")?.text().orEmpty().ifEmpty { "(no title)" },
        abstract = abstract?.ifEmpty { null },
        journal = article?.path("Journal", "Title")?.text(),
        published = article?.path("Journal", "JournalIssue", "PubDate")?.let(::date),
        types = article?.child("PublicationTypeList")?.children("PublicationType")?.map { it.text() }.orEmpty(),
        mesh = citation.child("MeshHeadingList")?.children("MeshHeading")
            ?.mapNotNull { it.child("DescriptorName")?.text() }.orEmpty(),
        pmcid = articleId(e.path("PubmedData", "ArticleIdList"), "pmc")?.uppercase(),
    )
}

private fun book(e: Element): Study {
    val doc = requireNotNull(e.child("BookDocument")) { "A PubMed book chapter without its document" }
    val pmid = requireNotNull(doc.child("PMID")) { "A PubMed book chapter without a PMID" }.text()
    return Study(
        uri = Study.page(pmid),
        pmid = pmid,
        doi = doi(e.path("PubmedBookData", "ArticleIdList")),
        title = (doc.child("ArticleTitle") ?: doc.path("Book", "BookTitle"))?.text().orEmpty().ifEmpty { "(no title)" },
        abstract = doc.child("Abstract")?.children("AbstractText")
            ?.joinToString("\n\n") { it.text() }?.ifEmpty { null },
        journal = doc.path("Book", "BookTitle")?.text(),
        published = doc.path("Book", "PubDate")?.let(::date),
        types = doc.children("PublicationType").map { it.text() }.ifEmpty { listOf("Book Chapter") },
        mesh = emptyList(),
    )
}

private fun doi(ids: Element?): String? = articleId(ids, "doi")?.lowercase()

private fun articleId(ids: Element?, type: String): String? =
    ids?.children("ArticleId")?.firstOrNull { it.getAttribute("IdType") == type }?.text()?.ifEmpty { null }

private fun date(e: Element): String? =
    e.child("MedlineDate")?.text()
        ?: listOfNotNull(e.child("Year"), e.child("Season") ?: e.child("Month"), e.child("Day"))
            .joinToString(" ") { it.text() }.ifEmpty { null }
