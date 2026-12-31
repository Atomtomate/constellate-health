package constellate.health

import com.github.ajalt.clikt.testing.test
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Every supplement here is invented: nothing of the owner's goes into this repository.
class CommandTest {
    private val dir: Path = createTempDirectory("supp-cli-test")
    private val env = mapOf("SUPP_DB" to dir.resolve("supplements.db").toString())
    private val today = LocalDate.of(2026, 6, 15)

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun run(vararg args: String) = supp(env, "/nonexistent", { today }).test(args.toList())

    @Test
    fun `add, list, stop and list again`() {
        val added = run(
            "add", "Inventium", "--dose", "2 drops", "--when", "with breakfast",
            "--form", "drops", "--since", "2026-01-05",
        )
        assertEquals(0, added.statusCode, added.output)
        assertEquals("Added #1: Inventium.\n", added.stdout)
        run("add", "Fictolin", "--dose", "1 capsule", "--when", "evening")

        assertEquals(
            """
            Id  Supplement  Form   Dose       When            Since       Until  Why
            #1  Inventium   drops  2 drops    with breakfast  2026-01-05  -      -
            #2  Fictolin    -      1 capsule  evening         -           -      -

            """.trimIndent(),
            run("list").stdout,
        )

        assertEquals("Stopped #1: Inventium, on 2026-06-15.\n", run("stop", "1").stdout)
        assertTrue(run("list").stdout.lines()[1].startsWith("#2"))
        assertEquals(3, run("list", "--all").stdout.trimEnd().lines().size)
    }

    @Test
    fun `stop takes a day`() {
        run("add", "Inventium", "--dose", "1", "--when", "morning")
        assertEquals("Stopped #1: Inventium, on 2026-02-01.\n", run("stop", "1", "--on", "2026-02-01").stdout)
    }

    @Test
    fun `an empty list says so`() {
        assertEquals("No current supplements. supp list --all shows stopped ones.\n", run("list").stdout)
        assertEquals("No supplements yet.\n", run("list", "--all").stdout)
    }

    @Test
    fun `mistakes are reported, not thrown`() {
        val noDose = run("add", "Inventium", "--when", "morning")
        assertEquals(1, noDose.statusCode)
        assertTrue(noDose.stderr.contains("--dose"), noDose.stderr)

        val badDate = run("add", "Inventium", "--dose", "1", "--when", "morning", "--since", "January")
        assertEquals(1, badDate.statusCode)
        assertTrue(badDate.stderr.contains("YYYY-MM-DD"), badDate.stderr)

        val unknown = run("stop", "7")
        assertEquals(1, unknown.statusCode)
        assertTrue(unknown.stderr.contains("There is no supplement #7."), unknown.stderr)

        run("add", "Inventium", "--dose", "1", "--when", "morning")
        val nothing = run("correct", "1")
        assertEquals(1, nothing.statusCode)
        assertTrue(nothing.stderr.contains("Nothing to correct"), nothing.stderr)
    }

    @Test
    fun `a store that cannot be opened is a one-line message`() {
        val folder = dir.resolve("a-folder").toFile().apply { mkdir() }
        val result = supp(mapOf("SUPP_DB" to folder.path), "/nonexistent", { today }).test("list")
        assertEquals(1, result.statusCode)
        assertTrue(result.stderr.startsWith("Cannot open the store"), result.stderr)
        assertEquals(1, result.stderr.trimEnd().lines().size, result.stderr)
    }

    @Test
    fun `garbled letters are refused before anything is stored`() {
        val result = run("add", "Fisch\uFFFDl", "--dose", "1", "--when", "morning")
        assertEquals(1, result.statusCode)
        assertTrue(result.stderr.contains("not UTF-8"), result.stderr)
        assertEquals("No supplements yet.\n", run("list", "--all").stdout)
        assertEquals("Added #1: Inventiöl.\n", run("add", "Inventiöl", "--dose", "1", "--when", "früh").stdout)
    }

    @Test
    fun `correct changes a field and can empty one`() {
        run("add", "Inventium", "--dose", "1", "--when", "morning", "--form", "capsule")
        assertEquals("Corrected #1: Inventium.\n", run("correct", "1", "--dose", "2", "--form", "").stdout)
        assertTrue(run("list").stdout.lines()[1].startsWith("#1  Inventium   -     2"), run("list").stdout)
    }

    @Test
    fun `the store's place follows --db, SUPP_DB, XDG_DATA_HOME and home, in that order`() {
        fun place(vararg env: Pair<String, String>) = defaultStorePath(mapOf(*env), "/h")
        assertEquals(Path.of("/a/b.db"), place("SUPP_DB" to "/a/b.db", "XDG_DATA_HOME" to "/x"))
        assertEquals(Path.of("/x/constellate-health/supplements.db"), place("XDG_DATA_HOME" to "/x"))
        assertEquals(Path.of("/h/.local/share/constellate-health/supplements.db"), place("XDG_DATA_HOME" to "rel"))
        assertEquals(Path.of("/h/.local/share/constellate-health/supplements.db"), place("SUPP_DB" to " "))

        val other = dir.resolve("other.db")
        run("--db", other.toString(), "add", "Inventium", "--dose", "1", "--when", "morning")
        assertEquals("No supplements yet.\n", run("list", "--all").stdout)
        assertTrue(other.toFile().exists())
    }

    private val fake = FakePubMed(
        listOf(
            Record(
                "11",
                title = "Inventium against nothing",
                types = listOf("Meta-Analysis"),
                abstract = "It helped nobody.",
            ),
            Record("12", title = "Inventium in invented mice"),
        ),
    )

    private fun runWith(vararg args: String) =
        supp(env, "/nonexistent", { today }, { Instant.parse("2026-06-15T08:00:00Z") }, { fake.pubMed() })
            .test(args.toList())

    @Test
    fun `a stream is added, fetched and read`() {
        val added = runWith("stream", "add", "inventium")
        assertEquals(0, added.statusCode, added.output)
        assertEquals("Added stream inventium: PubMed finds 2 studies for inventium\n" +
            "The first supp stream fetch brings them all, about 1 MB to download.\n", added.stdout)

        assertEquals("inventium (whole search): 2 came, 2 new, 0 changed.\n", runWith("stream", "fetch").stdout)
        val list = runWith("stream", "list").stdout
        assertTrue(list.startsWith("inventium: 2 studies, 2 unread, last run 2026-06-15 08:00"), list)

        val studies = runWith("studies").stdout
        assertTrue(studies.startsWith("#1  meta-analysis  Inventium against nothing\n"), studies)
        assertTrue("https://pubmed.ncbi.nlm.nih.gov/11/" in studies, studies)
        val none = "Nothing unread among meta-analyses, reviews and trials. --everything shows the rest.\n"
        assertEquals(none, runWith("studies").stdout)
        assertTrue(runWith("studies", "--everything").stdout.startsWith("#2  article  Inventium in invented mice"))

        val one = runWith("study", "1").stdout
        assertTrue(one.startsWith("Inventium against nothing\n"), one)
        assertTrue(one.trimEnd().endsWith("It helped nobody."), one)
    }

    @Test
    fun `a stream takes a search page, a term or a year to start from`() {
        runWith("stream", "add", "a", "https://pubmed.ncbi.nlm.nih.gov/?term=inventium%5Btiab%5D&sort=date")
        runWith("stream", "add", "b", "fictolin OR inventium", "--from", "2020")
        val list = runWith("stream", "list").stdout
        assertTrue("  inventium[tiab]\n" in list, list)
        assertTrue("  (fictolin OR inventium) AND (\"2020\"[dp] : \"3000\"[dp])\n" in list, list)

        val filtered = runWith("stream", "add", "c", "https://pubmed.ncbi.nlm.nih.gov/?term=x&filter=years.2020-2026")
        assertEquals(1, filtered.statusCode)
        assertTrue("side filters" in filtered.stderr, filtered.stderr)
        assertEquals(1, runWith("stream", "add", "a").statusCode)
    }

    @Test
    fun `a failed fetch says so, keeps what came, and exits with 1`() {
        runWith("stream", "add", "inventium")
        fake.withheld = setOf("12")
        val failed = runWith("stream", "fetch")
        assertEquals(1, failed.statusCode)
        assertTrue(failed.stderr.startsWith("inventium: failed, PubMed gave fewer records"), failed.stderr)
        assertTrue("Last run failed:" in runWith("stream", "list").stdout)
        assertEquals(1, runWith("studies", "--everything", "--keep").stdout.lines().count { it.startsWith("#") })
    }

    @Test
    fun `a stream PubMed finds nothing for, a taken or garbled name, are refused before anything is stored`() {
        fake.records = emptyList()
        val none = runWith("stream", "add", "inventium")
        assertEquals(1, none.statusCode)
        assertTrue("not added" in none.stderr, none.stderr)
        assertEquals(0, runWith("stream", "add", "inventium", "--anyway").statusCode)

        val asked = fake.asked.size
        assertEquals(1, runWith("stream", "add", "inventium").statusCode)
        assertEquals(asked, fake.asked.size, "a taken name is refused before PubMed is asked")

        val garbled = runWith("stream", "add", "inventi\uFFFDm")
        assertEquals(1, garbled.statusCode)
        assertTrue("garbled" in garbled.stderr, garbled.stderr)
        assertEquals(1, runWith("stream", "add", "x", "inventi\uFFFDm").statusCode)
        assertEquals(1, runWith("stream", "list").stdout.lines().count { it.startsWith("inventium:") })
    }

    @Test
    fun `a stream is corrected`() {
        runWith("stream", "add", "inventium")
        assertEquals(1, runWith("stream", "correct", "inventium").statusCode)
        val out = runWith("stream", "correct", "inventium", "--name", "fictolin", "--search", "fictolin")
        assertEquals(0, out.statusCode, out.output)
        assertTrue(runWith("stream", "list").stdout.startsWith("fictolin: 0 studies"))
    }

    @Test
    fun `who paid for a study is not shown as its kind`() {
        val types = listOf("Journal Article", "Research Support, Non-U.S. Gov't", "Review")
        fake.records = listOf(Record("21", types = types))
        runWith("stream", "add", "inventium")
        runWith("stream", "fetch")
        assertTrue(runWith("studies", "--everything").stdout.startsWith("#1  review  "))
    }
}
