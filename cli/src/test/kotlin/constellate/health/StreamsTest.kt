package constellate.health

import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

// Every stream and study here is invented: nothing of the owner's goes into this repository.
class StreamsTest {
    private val dir: Path = createTempDirectory("supp-streams")
    private val file = dir.resolve("supplements.db")
    private var clock = Instant.parse("2026-06-01T10:00:00Z")
    private val now = { clock }

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun <T> store(block: (Store) -> T): T = Store.open(file).use(block)

    private fun importers(fake: FakePubMed) =
        listOf(PubMedImporter(fake.pubMed(), today = { LocalDate.of(2026, 6, 15) }))

    private fun pmids(stream: String? = null, all: Boolean, everything: Boolean) = store { s ->
        s.studies(stream?.let { s.stream(it) }, all, everything).map { it.study.pmid }
    }

    private fun addStream(name: String = "inventium") =
        store { it.addStream(name, PubMedImporter.searchPage(name), clock) }

    private suspend fun run(fake: FakePubMed, name: String = "inventium", whole: Boolean = false): Run =
        Store.open(file).use { it.run(it.stream(name)!!, importers(fake), now, whole) }

    @Test
    fun `the first run brings the whole search, later ones only what is new or changed`() = runTest {
        addStream()
        val fake = FakePubMed(
            listOf(Record("1", entered = LocalDate.of(2026, 5, 1)), Record("2", entered = LocalDate.of(2026, 5, 2))),
        )
        assertEquals(Run(came = 2, new = 2, changed = 0, notSeen = 0, whole = true), run(fake))
        assertEquals(clock, store { it.stream("inventium")!!.checkpoint })

        clock = Instant.parse("2026-06-08T10:00:00Z")
        fake.records += Record("3", entered = LocalDate.of(2026, 6, 5))
        val second = run(fake)
        assertEquals(Run(came = 1, new = 1, changed = 0, notSeen = 0, whole = false), second)
        assertEquals(listOf("3", "2", "1"), pmids(all = true, everything = true))
    }

    @Test
    fun `a changed study is changed, and one retracted since comes back unread and first`() = runTest {
        addStream()
        val trial = Record("1", types = listOf("Randomized Controlled Trial"), entered = LocalDate.of(2026, 5, 1))
        val review = Record("2", types = listOf("Meta-Analysis"), entered = LocalDate.of(2026, 5, 2))
        val fake = FakePubMed(listOf(trial, review))
        run(fake)
        store { s -> s.markRead(s.studies(null, all = false, everything = true).map { it.id }, clock) }
        assertEquals(emptyList(), store { it.studies(null, all = false, everything = true) })

        clock = Instant.parse("2026-06-08T10:00:00Z")
        fake.records = listOf(
            trial.copy(types = trial.types + Study.RETRACTED, revised = LocalDate.of(2026, 6, 7)),
            fake.records[1].copy(title = "A corrected title", revised = LocalDate.of(2026, 6, 7)),
        )
        assertEquals(Run(came = 2, new = 0, changed = 2, notSeen = 0, whole = false), run(fake))
        val unread = store { it.studies(null, all = false, everything = false) }
        assertEquals(listOf("1"), unread.map { it.study.pmid })
        assertNotNull(unread.single().changed)
        assertEquals(listOf("1", "2"), pmids(all = true, everything = false))
    }

    @Test
    fun `a failed run keeps what came, leaves the checkpoint, and says why`() = runTest {
        addStream()
        val fake = FakePubMed((1..3).map { Record("$it", entered = LocalDate.of(2026, 5, it)) })
        fake.withheld = setOf("2")
        assertFailsWith<IllegalStateException> { run(fake) }
        val stream = store { it.stream("inventium")!! }
        assertNull(stream.checkpoint)
        assertNotNull(stream.lastFailure)
        assertEquals(listOf("3", "1"), pmids(all = true, everything = true))

        fake.withheld = emptySet()
        assertEquals(Run(came = 3, new = 1, changed = 0, notSeen = 0, whole = true), run(fake))
        assertNull(store { it.stream("inventium")!!.lastFailure })
    }

    @Test
    fun `a whole run marks what the search no longer finds, and nothing is deleted`() = runTest {
        addStream()
        val fake = FakePubMed((1..3).map { Record("$it") })
        run(fake)
        fake.records = fake.records.take(2)
        assertEquals(1, run(fake, whole = true).notSeen)
        assertEquals(2 to 2, store { it.counts(it.stream("inventium")!!) })
        fake.records = (1..3).map { Record("$it") }
        assertEquals(0, run(fake, whole = true).notSeen)
        assertEquals(3 to 3, store { it.counts(it.stream("inventium")!!) })
    }

    @Test
    fun `strong evidence is shown by default, each study once however many streams find it`() = runTest {
        addStream("inventium")
        addStream("fictolin")
        val fake = FakePubMed(
            listOf(
                Record("1", types = listOf("Journal Article")),
                Record("2", types = listOf("Randomized Controlled Trial")),
                Record("3", types = listOf("Systematic Review")),
            ),
        )
        run(fake, "inventium")
        // New is new to the stream, though the store had them.
        assertEquals(Run(came = 3, new = 3, changed = 0, notSeen = 0, whole = true), run(fake, "fictolin"))
        assertEquals(listOf("3", "2"), pmids(all = false, everything = false))
        assertEquals(listOf("3", "2", "1"), pmids(all = false, everything = true))
        val fictolin = store { it.stream("fictolin")!! }
        store { s -> s.markRead(s.studies(fictolin, all = false, everything = true).map { it.id }, clock) }
        assertEquals(emptyList(), store { it.studies(null, all = false, everything = true) })
    }

    @Test
    fun `a study keeps its PubMed Central number in the store`() = runTest {
        addStream()
        run(FakePubMed(listOf(Record("1", pmcid = "PMC0000001"))))
        assertEquals("PMC0000001", store { it.study(1) }!!.pmcid)
    }

    @Test
    fun `stream names are unique`() {
        addStream()
        assertFailsWith<StoreError> { addStream() }
        assertFailsWith<StoreError> { addStream(" ") }
    }

    @Test
    fun `a study read in one stream stays read when another stream finds it`() = runTest {
        addStream("inventium")
        val fake = FakePubMed(listOf(Record("1", types = listOf("Meta-Analysis"))))
        run(fake, "inventium")
        store { s -> s.markRead(s.studies(null, all = false, everything = true).map { it.id }, clock) }
        addStream("fictolin")
        run(fake, "fictolin")
        assertEquals(emptyList(), pmids(all = false, everything = true))
        assertEquals(1 to 0, store { it.counts(it.stream("fictolin")!!) })
    }

    @Test
    fun `a study a whole run no longer finds keeps its number and read state, and comes back the same`() = runTest {
        addStream()
        val fake = FakePubMed((1..2).map { Record("$it") })
        run(fake)
        val id = store { s -> s.studies(null, all = false, everything = true).first { it.study.pmid == "2" }.id }
        store { it.markRead(listOf(id), clock) }
        fake.records = fake.records.take(1)
        run(fake, whole = true)
        assertNotNull(store { it.study(id) })
        assertEquals(listOf("1"), pmids(all = true, everything = true))
        fake.records = (1..2).map { Record("$it") }
        assertEquals(Run(came = 2, new = 0, changed = 0, notSeen = 0, whole = true), run(fake, whole = true))
        val back = store { s -> s.studies(null, all = true, everything = true).first { it.study.pmid == "2" } }
        assertEquals(id, back.id)
        assertNotNull(back.read)
    }

    @Test
    fun `a corrected search is fetched whole next time, a renamed stream keeps its checkpoint`() = runTest {
        addStream()
        run(FakePubMed(listOf(Record("1"))))
        val renamed = store { it.correctStream("inventium", "inventium-x", null) }
        assertNotNull(renamed.checkpoint)
        val searched = store { it.correctStream("inventium-x", null, PubMedImporter.searchPage("fictolin")) }
        assertNull(searched.checkpoint)
        assertFailsWith<StoreError> { store { it.correctStream("nothing", "x", null) } }
    }
}
