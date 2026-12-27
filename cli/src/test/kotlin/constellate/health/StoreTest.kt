package constellate.health

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.LocalDate
import kotlin.io.path.createDirectory
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Every supplement here is invented: nothing of the owner's goes into this repository.
class StoreTest {
    private val dir: Path = createTempDirectory("supp-test")
    private val file: Path = dir.resolve("nested").resolve("supplements.db")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun <T> store(block: (Store) -> T): T = Store.open(file).use(block)

    @Test
    fun `an added supplement is listed with what was given`() {
        val jan5 = LocalDate.of(2026, 1, 5)
        val added = store {
            it.add(NewSupplement("Inventium", "2 drops", "with breakfast", "drops", jan5, "a test"))
        }
        val listed = store { it.list() }
        assertEquals(listOf(added), listed)
        assertEquals(Supplement(1, "Inventium", "drops", "2 drops", "with breakfast", jan5, null, "a test"), added)
    }

    @Test
    fun `a stopped supplement leaves the current list but stays in the whole one`() {
        store {
            it.add(NewSupplement("Inventium", "1", "morning"))
            it.add(NewSupplement("Fictolin", "2", "evening"))
            it.stop(1, LocalDate.of(2026, 3, 1))
        }
        assertEquals(listOf("Fictolin"), store { it.list() }.map { it.name })
        val all = store { it.list(includeStopped = true) }
        assertEquals(listOf(1L, 2L), all.map { it.id })
        assertEquals(LocalDate.of(2026, 3, 1), all[0].until)
    }

    @Test
    fun `ids are never given out twice`() {
        store {
            it.add(NewSupplement("Inventium", "1", "morning"))
            it.add(NewSupplement("Fictolin", "1", "morning"))
        }
        // Even a row removed by hand does not free its id.
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { it.executeUpdate("DELETE FROM supplement WHERE id = 2") }
        }
        assertEquals(3, store { it.add(NewSupplement("Madeupium", "1", "noon")) }.id)
    }

    @Test
    fun `stopping twice or an unknown id is refused`() {
        store { it.add(NewSupplement("Inventium", "1", "morning")) }
        store { it.stop(1, LocalDate.of(2026, 3, 1)) }
        fun refusal(id: Long) = assertFailsWith<StoreError> { store { it.stop(id, LocalDate.of(2026, 3, 2)) } }.message
        assertEquals("#1 was already stopped on 2026-03-01.", refusal(1))
        assertEquals("There is no supplement #9.", refusal(9))
    }

    @Test
    fun `a supplement cannot stop before it started`() {
        store { it.add(NewSupplement("Inventium", "1", "morning", since = LocalDate.of(2026, 5, 1))) }
        assertFailsWith<StoreError> { store { it.stop(1, LocalDate.of(2026, 4, 30)) } }
        assertNull(store { it.get(1) }!!.until)
    }

    @Test
    fun `required fields cannot be blank and optional ones are trimmed`() {
        assertFailsWith<StoreError> { store { it.add(NewSupplement("  ", "1", "morning")) } }
        assertFailsWith<StoreError> { store { it.add(NewSupplement("Inventium", "", "morning")) } }
        assertFailsWith<StoreError> { store { it.add(NewSupplement("Inventium", "1", " ")) } }
        val added = store { it.add(NewSupplement(" Inventium ", " 1 ", " morning ", form = "  ", why = " x ")) }
        assertEquals(Supplement(1, "Inventium", null, "1", "morning", null, null, "x"), added)
    }

    @Test
    fun `a correction changes only what it names, and can empty an optional field`() {
        store { it.add(NewSupplement("Inventium", "1", "morning", form = "capsule", why = "a test")) }
        val fixed = store {
            it.correct(1, Correction(dose = "2", form = Change.Clear, since = Change.Set(LocalDate.of(2026, 2, 2))))
        }
        assertEquals(Supplement(1, "Inventium", null, "2", "morning", LocalDate.of(2026, 2, 2), null, "a test"), fixed)
        assertEquals(fixed, store { it.get(1) })
    }

    @Test
    fun `a correction can take back a stop`() {
        store { it.add(NewSupplement("Inventium", "1", "morning")) }
        store { it.stop(1, LocalDate.of(2026, 3, 1)) }
        store { it.correct(1, Correction(until = Change.Clear)) }
        assertEquals(listOf(1L), store { it.list() }.map { it.id })
    }

    @Test
    fun `the store file is readable by its owner only`() {
        store { }
        val perms = runCatching { Files.getPosixFilePermissions(file) }.getOrNull() ?: return
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms)
    }

    @Test
    fun `a store inside a git repository is refused`() {
        val repo = dir.resolve("repo").createDirectory()
        repo.resolve(".git").createDirectory()
        val inside = repo.resolve("data").resolve("supplements.db")
        val e = assertFailsWith<StoreError> { Store.open(inside) }
        assertTrue(e.message!!.contains("never goes into a repository"))
        assertTrue(Files.notExists(inside))
    }

    @Test
    fun `a link into a git repository is caught too`() {
        val repo = dir.resolve("repo").createDirectory()
        repo.resolve(".git").createDirectory()
        val link = Files.createSymbolicLink(dir.resolve("link"), repo)
        assertEquals(repo.toRealPath(), gitWorkTreeAround(link.resolve("supplements.db")))
    }

    @Test
    fun `a link followed by dot-dot into a git repository is refused, and nothing is written`() {
        val repo = dir.resolve("repo").createDirectory()
        repo.resolve(".git").createDirectory()
        val sub = repo.resolve("sub").createDirectory()
        val outside = dir.resolve("outside").createDirectory()
        val link = Files.createSymbolicLink(outside.resolve("link"), sub)
        assertFailsWith<StoreError> { Store.open(link.resolve("..").resolve("s.db")) }
        assertFailsWith<StoreError> { Store.open(link.resolve("..").resolve("new").resolve("s.db")) }
        assertTrue(Files.notExists(repo.resolve("s.db")))
        assertTrue(Files.notExists(repo.resolve("new")))
    }

    @Test
    fun `a missing folder and dot-dot cannot hide a link into a git repository`() {
        val repo = dir.resolve("repo").createDirectory()
        repo.resolve(".git").createDirectory()
        Files.createSymbolicLink(dir.resolve("link"), repo)
        val sneaky = dir.resolve("missing").resolve("..").resolve("link").resolve("s.db")
        assertEquals(repo.toRealPath(), gitWorkTreeAround(sneaky))
    }

    @Test
    fun `a store from a newer supp is refused`() {
        store { }
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { it.executeUpdate("PRAGMA user_version = 99") }
        }
        assertFailsWith<StoreError> { store { } }
    }
}
