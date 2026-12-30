package constellate.health

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.time.LocalDate

/** One supplement as the store keeps it. A stopped one keeps its row, with [until] set. */
data class Supplement(
    val id: Long,
    val name: String,
    val form: String?,
    val dose: String,
    val timing: String,
    val since: LocalDate?,
    val until: LocalDate?,
    val why: String?,
)

data class NewSupplement(
    val name: String,
    val dose: String,
    val timing: String,
    val form: String? = null,
    val since: LocalDate? = null,
    val why: String? = null,
)

/**
 * A correction to a supplement. A null field stays as it is; [Change.Clear] empties an optional
 * field.
 */
data class Correction(
    val name: String? = null,
    val dose: String? = null,
    val timing: String? = null,
    val form: Change<String>? = null,
    val since: Change<LocalDate>? = null,
    val until: Change<LocalDate>? = null,
    val why: Change<String>? = null,
)

sealed interface Change<out T> {
    data class Set<T>(val value: T) : Change<T>
    data object Clear : Change<Nothing>
}

/** A request the store refuses, with a message meant for the owner. */
class StoreError(message: String) : Exception(message)

/**
 * The supplements, in one SQLite file. Ids come from AUTOINCREMENT, so an id is never given out
 * twice, and nothing here deletes a row.
 */
class Store private constructor(internal val conn: Connection) : AutoCloseable {

    fun add(new: NewSupplement): Supplement {
        val row = Supplement(
            id = 0,
            name = required("name", new.name),
            form = optional(new.form),
            dose = required("dose", new.dose),
            timing = required("when", new.timing),
            since = new.since,
            until = null,
            why = optional(new.why),
        )
        val id = conn.prepareStatement(
            "INSERT INTO supplement (name, form, dose, timing, since, until, why) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
        ).use { st ->
            bind(st, row)
            st.executeUpdate()
            st.generatedKeys.use { keys -> keys.next(); keys.getLong(1) }
        }
        return row.copy(id = id)
    }

    /** Current supplements, or every one with [includeStopped], by id. */
    fun list(includeStopped: Boolean = false): List<Supplement> {
        val where = if (includeStopped) "" else " WHERE until IS NULL"
        return conn.prepareStatement("SELECT * FROM supplement$where ORDER BY id").use { st ->
            st.executeQuery().use { rs -> generateSequence { if (rs.next()) read(rs) else null }.toList() }
        }
    }

    fun get(id: Long): Supplement? =
        conn.prepareStatement("SELECT * FROM supplement WHERE id = ?").use { st ->
            st.setLong(1, id)
            st.executeQuery().use { rs -> if (rs.next()) read(rs) else null }
        }

    /** Records that supplement [id] was stopped [on] that day. */
    fun stop(id: Long, on: LocalDate): Supplement {
        val old = existing(id)
        if (old.until != null) throw StoreError("#$id was already stopped on ${old.until}.")
        return save(old.copy(until = on))
    }

    fun correct(id: Long, c: Correction): Supplement {
        val old = existing(id)
        return save(
            old.copy(
                name = c.name?.let { required("name", it) } ?: old.name,
                dose = c.dose?.let { required("dose", it) } ?: old.dose,
                timing = c.timing?.let { required("when", it) } ?: old.timing,
                form = apply(c.form, old.form) { optional(it) },
                since = apply(c.since, old.since) { it },
                until = apply(c.until, old.until) { it },
                why = apply(c.why, old.why) { optional(it) },
            ),
        )
    }

    override fun close() = conn.close()

    private fun existing(id: Long) = get(id) ?: throw StoreError("There is no supplement #$id.")

    private fun save(row: Supplement): Supplement {
        if (row.since != null && row.until != null && row.until < row.since) {
            throw StoreError("#${row.id} cannot stop on ${row.until}, before it started on ${row.since}.")
        }
        conn.prepareStatement(
            "UPDATE supplement SET name = ?, form = ?, dose = ?, timing = ?, since = ?, until = ?, " +
                "why = ? WHERE id = ?",
        ).use { st ->
            bind(st, row)
            st.setLong(8, row.id)
            st.executeUpdate()
        }
        return row
    }

    private fun bind(st: java.sql.PreparedStatement, row: Supplement) {
        st.setString(1, row.name)
        st.setString(2, row.form)
        st.setString(3, row.dose)
        st.setString(4, row.timing)
        st.setString(5, row.since?.toString())
        st.setString(6, row.until?.toString())
        st.setString(7, row.why)
    }

    private fun read(rs: ResultSet) = Supplement(
        id = rs.getLong("id"),
        name = rs.getString("name"),
        form = rs.getString("form"),
        dose = rs.getString("dose"),
        timing = rs.getString("timing"),
        since = rs.getString("since")?.let(LocalDate::parse),
        until = rs.getString("until")?.let(LocalDate::parse),
        why = rs.getString("why"),
    )

    companion object {
        /**
         * The schema, one step per version, each step its statements; `PRAGMA user_version` says
         * how many steps have run.
         */
        private val MIGRATIONS = listOf(
            listOf(
                """
            CREATE TABLE supplement (
                id     INTEGER PRIMARY KEY AUTOINCREMENT,
                name   TEXT NOT NULL,
                form   TEXT,
                dose   TEXT NOT NULL,
                timing TEXT NOT NULL,
                since  TEXT,
                until  TEXT,
                why    TEXT
            )
            """,
            ),
            // The investigation streams: a stream is a standing search; a study is kept once,
            // however many streams find it.
            listOf(
                """
                CREATE TABLE stream (
                    id           INTEGER PRIMARY KEY AUTOINCREMENT,
                    name         TEXT NOT NULL UNIQUE,
                    search       TEXT NOT NULL,
                    created      TEXT NOT NULL,
                    checkpoint   TEXT,
                    last_run     TEXT,
                    last_failure TEXT
                )
                """,
                """
                CREATE TABLE study (
                    id         INTEGER PRIMARY KEY AUTOINCREMENT,
                    uri        TEXT NOT NULL UNIQUE,
                    pmid       TEXT NOT NULL,
                    doi        TEXT,
                    title      TEXT NOT NULL,
                    abstract   TEXT,
                    journal    TEXT,
                    published  TEXT,
                    types      TEXT NOT NULL,
                    mesh       TEXT NOT NULL,
                    pmcid      TEXT,
                    first_seen TEXT NOT NULL,
                    changed    TEXT
                )
                """,
                """
                CREATE TABLE stream_study (
                    stream_id      INTEGER NOT NULL REFERENCES stream (id),
                    study_id       INTEGER NOT NULL REFERENCES study (id),
                    first_seen     TEXT NOT NULL,
                    read           TEXT,
                    not_seen_since TEXT,
                    PRIMARY KEY (stream_id, study_id)
                )
                """,
            ),
        )

        fun open(path: Path): Store {
            // The guard and everything after it use the same resolved path, so what is checked
            // is what is opened.
            val file = resolvedPath(path)
            val repo = gitWorkTreeAbove(file)
            if (repo != null) {
                throw StoreError(
                    "The store $path would be inside the git repository $repo. Health data never " +
                        "goes into a repository: point SUPP_DB or --db somewhere else.",
                )
            }
            try {
                file.parent?.let(Files::createDirectories)
                createPrivateFile(file)
                val conn = DriverManager.getConnection("jdbc:sqlite:$file")
                try {
                    migrate(conn)
                } catch (e: Exception) {
                    conn.close()
                    throw e
                }
                return Store(conn)
            } catch (e: IOException) {
                throw StoreError("Cannot open the store $path: ${e.message}")
            } catch (e: SQLException) {
                throw StoreError("Cannot open the store $path: ${e.message}")
            }
        }

        private fun migrate(conn: Connection) {
            val version = conn.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> rs.next(); rs.getInt(1) }
            }
            if (version > MIGRATIONS.size) {
                throw StoreError(
                    "The store is at schema version $version; this supp knows ${MIGRATIONS.size}. " +
                        "Update supp.",
                )
            }
            for (step in version until MIGRATIONS.size) {
                conn.autoCommit = false
                try {
                    conn.createStatement().use { st ->
                        MIGRATIONS[step].forEach { st.executeUpdate(it) }
                        st.executeUpdate("PRAGMA user_version = ${step + 1}")
                    }
                    conn.commit()
                } catch (e: Exception) {
                    conn.rollback()
                    throw e
                } finally {
                    conn.autoCommit = true
                }
            }
        }

        /**
         * Creates the store's file, if it is not there, so that only the owner may read it, where
         * the file system knows owners.
         */
        private fun createPrivateFile(path: Path) {
            try {
                val ownerOnly = PosixFilePermissions.fromString("rw-------")
                Files.createFile(path, PosixFilePermissions.asFileAttribute(ownerOnly))
            } catch (_: FileAlreadyExistsException) {
                // There already, or made by another supp just now.
            } catch (_: UnsupportedOperationException) {
                try {
                    Files.createFile(path)
                } catch (_: FileAlreadyExistsException) {
                }
            }
        }

        private fun required(field: String, value: String): String =
            readable(value).trim().ifEmpty { throw StoreError("The $field cannot be empty.") }

        private fun optional(value: String?): String? = value?.let(::readable)?.trim()?.ifEmpty { null }

        /**
         * Java turns letters it cannot read in a non-UTF-8 locale into U+FFFD. Stored, they would
         * be lost for good, so such text is refused.
         */
        internal fun readable(value: String): String {
            if ('\uFFFD' in value) {
                throw StoreError(
                    "Some letters arrived garbled, so nothing was stored: the terminal's locale is " +
                        "not UTF-8. Run export LANG=C.UTF-8 and try again.",
                )
            }
            return value
        }

        private fun <T> apply(change: Change<T>?, old: T?, clean: (T) -> T?): T? = when (change) {
            null -> old
            Change.Clear -> null
            is Change.Set -> clean(change.value)
        }
    }
}

/**
 * Where [path] really leads: links are followed, and `..` is taken after them, as the operating
 * system does, as far as the path exists. What does not exist yet holds no link.
 */
fun resolvedPath(path: Path): Path {
    var current = path.toAbsolutePath()
    // A `..` after a part that does not exist can bring the path back to a link; a second round
    // follows it. Each round only ever ends in a path without links up to its deepest existing
    // part, so a few rounds settle.
    repeat(8) {
        var existing = current
        while (!Files.exists(existing)) existing = existing.parent ?: break
        val next = if (Files.exists(existing)) {
            existing.toRealPath().resolve(existing.relativize(current)).normalize()
        } else {
            current.normalize()
        }
        if (next == current) return next
        current = next
    }
    return current
}

/** The git work tree that holds [file], if any: the nearest folder above it with a `.git`. */
fun gitWorkTreeAbove(file: Path): Path? =
    generateSequence(file.parent) { it.parent }.firstOrNull { Files.exists(it.resolve(".git")) }

/** The git work tree that [path] would lead into, if any, links followed. */
fun gitWorkTreeAround(path: Path): Path? = gitWorkTreeAbove(resolvedPath(path))
