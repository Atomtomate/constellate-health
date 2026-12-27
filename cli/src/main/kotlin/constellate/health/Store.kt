package constellate.health

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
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
class Store private constructor(private val conn: Connection) : AutoCloseable {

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
        /** The schema, one step per version; `PRAGMA user_version` says how many have run. */
        private val MIGRATIONS = listOf(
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
        )

        fun open(path: Path): Store {
            val repo = gitWorkTreeAround(path)
            if (repo != null) {
                throw StoreError(
                    "The store $path would be inside the git repository $repo. Health data never " +
                        "goes into a repository: point SUPP_DB or --db somewhere else.",
                )
            }
            val absolute = path.toAbsolutePath()
            absolute.parent?.let(Files::createDirectories)
            if (Files.notExists(absolute)) createPrivateFile(absolute)
            val conn = DriverManager.getConnection("jdbc:sqlite:$absolute")
            try {
                migrate(conn)
            } catch (e: Exception) {
                conn.close()
                throw e
            }
            return Store(conn)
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
                        st.executeUpdate(MIGRATIONS[step])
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

        /** Only the owner may read the file, where the file system knows owners. */
        private fun createPrivateFile(path: Path) {
            try {
                val ownerOnly = PosixFilePermissions.fromString("rw-------")
                Files.createFile(path, PosixFilePermissions.asFileAttribute(ownerOnly))
            } catch (_: UnsupportedOperationException) {
                Files.createFile(path)
            }
        }

        private fun required(field: String, value: String): String =
            value.trim().ifEmpty { throw StoreError("The $field cannot be empty.") }

        private fun optional(value: String?): String? = value?.trim()?.ifEmpty { null }

        private fun <T> apply(change: Change<T>?, old: T?, clean: (T) -> T?): T? = when (change) {
            null -> old
            Change.Clear -> null
            is Change.Set -> clean(change.value)
        }
    }
}

/**
 * The git work tree that holds [path], if any: the nearest folder above it with a `.git`. Links
 * are followed as far as the path exists, so a link into a repository is caught too.
 */
fun gitWorkTreeAround(path: Path): Path? {
    val file = if (Files.exists(path)) path.toRealPath() else path.toAbsolutePath().normalize()
    val folder = file.parent ?: return null
    val existing = generateSequence(folder) { it.parent }.first { Files.exists(it) }
    val real = existing.toRealPath().resolve(existing.relativize(folder))
    return generateSequence(real) { it.parent }.firstOrNull { Files.exists(it.resolve(".git")) }
}
