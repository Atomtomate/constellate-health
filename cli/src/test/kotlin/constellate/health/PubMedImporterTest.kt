package constellate.health

import constellate.framework.NotFound
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest

// Every record here is invented: nothing of the owner's goes into this repository.
class PubMedImporterTest {
    private val search = PubMedImporter.searchPage("inventium")

    private fun importer(fake: FakePubMed, limit: Int = PubMedImporter.LIMIT) =
        PubMedImporter(fake.pubMed(), today = { LocalDate.of(2026, 6, 15) }, limit = limit)

    private fun records(n: Int, from: LocalDate = LocalDate.of(2026, 1, 1)) =
        (1..n).map { Record(pmid = "${1000 + it}", entered = from.plusDays(it.toLong())) }

    @Test
    fun `it takes PubMed's search pages and study pages, and nothing else`() {
        val importer = importer(FakePubMed(emptyList()))
        listOf(
            search,
            "https://pubmed.ncbi.nlm.nih.gov/?term=inventium&sort=date&size=200",
            "https://pubmed.ncbi.nlm.nih.gov?term=inventium",
            "https://pubmed.ncbi.nlm.nih.gov/12345678/",
            "https://pubmed.ncbi.nlm.nih.gov/12345678",
        ).forEach { assertTrue(importer.accepts(it), it) }
        listOf(
            "https://pubmed.ncbi.nlm.nih.gov/?term=inventium&filter=pubt.meta-analysis",
            "https://pubmed.ncbi.nlm.nih.gov/?term=",
            "https://pubmed.ncbi.nlm.nih.gov/?term=a&term=b",
            "https://example.org/?term=inventium",
            "https://pubmed.ncbi.nlm.nih.gov/trending/",
        ).forEach { assertFalse(importer.accepts(it), it) }
    }

    @Test
    fun `a search page's term is read back as written`() {
        val term = "(inventium[tiab] OR \"fictolin\"[mh]) AND humans[mh]"
        assertEquals(term, PubMedImporter.termOf(PubMedImporter.searchPage(term)))
        assertEquals("inventium trial", PubMedImporter.termOf("https://pubmed.ncbi.nlm.nih.gov/?term=inventium+trial"))
    }

    @Test
    fun `a search brings every study it finds, read from PubMed's record`() = runTest {
        val trial = Record(
            "2001",
            title = "An <i>invented</i> trial",
            types = listOf("Randomized Controlled Trial"),
            mesh = listOf("Humans"),
        )
        val fake = FakePubMed(records(3) + trial)
        val studies = importer(fake).import(search).toList()
        assertEquals(listOf("1001", "1002", "1003", "2001"), studies.map { it.pmid })
        assertEquals(
            Study(
                uri = "https://pubmed.ncbi.nlm.nih.gov/2001/",
                pmid = "2001",
                doi = "10.0000/invent.2001",
                title = "An invented trial",
                abstract = "Inventium was given to invented people.",
                journal = "Journal of Invented Results",
                published = "2026 Jan",
                types = listOf("Randomized Controlled Trial"),
                mesh = listOf("Humans"),
            ),
            studies.last(),
        )
    }

    @Test
    fun `a search over PubMed's limit is split by entry date, and each study comes once`() = runTest {
        val fake = FakePubMed(records(23))
        val studies = importer(fake, limit = 5).import(search).toList()
        assertEquals(records(23).map { it.pmid }.sorted(), studies.map { it.pmid }.sorted())
        assertTrue(fake.asked.count { "efetch" in it } >= 5)
    }

    @Test
    fun `since narrows to what was entered or revised from two days before, by PubMed's own clock`() = runTest {
        val importer = importer(FakePubMed(emptyList()))
        // 03:00 UTC on 10 June is still 9 June in New York.
        val narrowed = importer.since(search, Instant.parse("2026-06-10T03:00:00Z"))!!
        assertEquals(
            "(inventium) AND ((\"2026/06/07\"[edat] : \"3000\"[edat]) OR (\"2026/06/07\"[lr] : \"3000\"[lr]))",
            PubMedImporter.termOf(narrowed),
        )
        assertTrue(importer.accepts(narrowed))
        assertNull(importer.since("https://pubmed.ncbi.nlm.nih.gov/12345678/", Instant.EPOCH))
    }

    @Test
    fun `a narrowed search brings new studies and old ones revised since, such as a retraction`() = runTest {
        val old = Record(
            "3001",
            entered = LocalDate.of(2020, 3, 3),
            revised = LocalDate.of(2026, 6, 12),
            types = listOf("Retracted Publication"),
        )
        val recent = Record("3002", entered = LocalDate.of(2026, 6, 11))
        val fake = FakePubMed(listOf(recent, old, Record("3003", entered = LocalDate.of(2025, 1, 1))))
        val importer = importer(fake)
        val narrowed = importer.since(search, Instant.parse("2026-06-12T12:00:00Z"))!!
        assertEquals(listOf("3002", "3001"), importer.import(narrowed).toList().map { it.pmid })
    }

    @Test
    fun `a study page brings that study, and an unknown one is not found`() = runTest {
        val importer = importer(FakePubMed(records(2)))
        assertEquals("1002", importer.import("https://pubmed.ncbi.nlm.nih.gov/1002/").toList().single().pmid)
        val missing = "https://pubmed.ncbi.nlm.nih.gov/999/"
        assertEquals(missing, assertFailsWith<NotFound> { importer.import(missing).toList() }.uri)
    }

    @Test
    fun `a busy PubMed is asked again, a refusal is not`() = runTest {
        val fake = FakePubMed(records(2))
        fake.failures.addAll(listOf(503, 429))
        assertEquals(2, importer(fake).import(search).toList().size)

        fake.failures.add(400)
        assertFailsWith<IOException> { importer(fake).import(search).toList() }

        fake.failures.addAll(listOf(503, 503, 503, 503))
        assertFailsWith<IOException> { importer(fake).import(search).toList() }
    }

    @Test
    fun `a study listed but not given is asked for again once, then the import fails`() = runTest {
        val fake = FakePubMed(records(3))
        fake.withheld = setOf("1002")
        val came = mutableListOf<String>()
        assertFailsWith<IllegalStateException> { importer(fake).import(search).collect { came += it.pmid } }
        // What came before the failure came, twice.
        assertEquals(listOf("1001", "1003", "1001", "1003"), came)
    }

    @Test
    fun `a refused API key is said so, and never repeated`() = runTest {
        val fake = FakePubMed(records(1))
        fake.failures.add(400)
        fake.failureBody = """{"error":"API key invalid","api-key":"invented-key-123","type":"invalid"}"""
        val importer = PubMedImporter(fake.pubMed(apiKey = "invented-key-123"))
        val failure = assertFailsWith<IOException> { importer.import(search).toList() }
        assertEquals("NCBI refused the API key in NCBI_API_KEY (answer 400)", failure.message)
    }

    @Test
    fun `a lost connection is named, and tried again`() = runTest {
        val fake = FakePubMed(records(1))
        fake.unreachable = 1
        assertEquals(1, importer(fake).import(search).toList().size)
        fake.unreachable = 4
        val failure = assertFailsWith<IOException> { importer(fake).import(search).toList() }
        assertEquals("PubMed could not be reached (IOException)", failure.message)
    }

    @Test
    fun `an answer that holds no records is a failure, not an empty result`() {
        val error = "<eFetchResult><ERROR>Unable to obtain query #1</ERROR></eFetchResult>"
        assertFailsWith<IOException> { studiesIn(error) }
    }
}
