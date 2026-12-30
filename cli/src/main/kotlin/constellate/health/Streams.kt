package constellate.health

import constellate.framework.Importer
import java.sql.ResultSet
import java.time.Instant

/** An investigation stream: a name, and the address of its standing search. */
data class Stream(
    val id: Long,
    val name: String,
    val search: String,
    val created: Instant,
    /** When the last whole run began; null before the first. */
    val checkpoint: Instant?,
    val lastRun: Instant?,
    val lastFailure: String?,
)

/** A study as a stream shows it. */
data class Seen(
    val id: Long,
    val study: Study,
    val firstSeen: Instant,
    val read: Instant?,
    val changed: Instant?,
)

/** What one run of a stream brought. */
data class Run(val came: Int, val new: Int, val changed: Int, val notSeen: Int, val whole: Boolean)

private const val NEW = 0
private const val CHANGED = 1
private const val SAME = 2

/** The name a new stream may have; refused if it is empty, garbled or taken. */
fun Store.newStreamName(name: String): String {
    val clean = Store.readable(name).trim().ifEmpty { throw StoreError("A stream needs a name.") }
    if (stream(clean) != null) throw StoreError("There is a stream called $clean already.")
    return clean
}

fun Store.addStream(name: String, search: String, now: Instant): Stream {
    val clean = newStreamName(name)
    Store.readable(search)
    conn.prepareStatement("INSERT INTO stream (name, search, created) VALUES (?, ?, ?)").use { st ->
        st.setString(1, clean)
        st.setString(2, search)
        st.setString(3, now.toString())
        st.executeUpdate()
    }
    return requireNotNull(stream(clean))
}

/**
 * Corrects a stream's name or search. A new search is a new standing search: its next run brings
 * all of it, and what it no longer finds is marked so; nothing is deleted.
 */
fun Store.correctStream(name: String, newName: String?, newSearch: String?): Stream {
    val old = stream(name) ?: throw StoreError("There is no stream called $name.")
    val renamed = newName?.takeIf { it.trim() != old.name }?.let { newStreamName(it) } ?: old.name
    val search = newSearch?.let { Store.readable(it) } ?: old.search
    conn.prepareStatement(
        "UPDATE stream SET name = ?, search = ?, checkpoint = CASE WHEN search = ? THEN checkpoint END WHERE id = ?",
    ).use { st ->
        st.setString(1, renamed)
        st.setString(2, search)
        st.setString(3, search)
        st.setLong(4, old.id)
        st.executeUpdate()
    }
    return requireNotNull(stream(renamed))
}

fun Store.streams(): List<Stream> =
    conn.prepareStatement("SELECT * FROM stream ORDER BY id").use { st ->
        st.executeQuery().use { rs -> generateSequence { if (rs.next()) readStream(rs) else null }.toList() }
    }

fun Store.stream(name: String): Stream? =
    conn.prepareStatement("SELECT * FROM stream WHERE name = ?").use { st ->
        st.setString(1, name.trim())
        st.executeQuery().use { rs -> if (rs.next()) readStream(rs) else null }
    }

/** How many studies a stream holds, and how many of them are unread. */
fun Store.counts(stream: Stream): Pair<Int, Int> =
    conn.prepareStatement(
        "SELECT COUNT(*), COUNT(*) - COUNT(read) FROM stream_study WHERE stream_id = ? AND not_seen_since IS NULL",
    ).use { st ->
        st.setLong(1, stream.id)
        st.executeQuery().use { rs -> rs.next(); rs.getInt(1) to rs.getInt(2) }
    }

/**
 * Keeps [study] as found by [stream] at [now]: NEW if the stream did not have it, else CHANGED or
 * SAME by the study's equality. A
 * study that comes retracted when it was not before is shown again, as unread.
 */
private fun Store.keep(stream: Stream, study: Study, now: Instant): Int {
    val old = studyAt(study.uri)
    val outcome: Int
    val id: Long
    if (old == null) {
        outcome = NEW
        id = conn.prepareStatement(
            "INSERT INTO study (uri, pmid, doi, title, abstract, journal, published, types, mesh, pmcid, " +
                "first_seen) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { st ->
            bindStudy(st, study)
            st.setString(11, now.toString())
            st.executeUpdate()
            st.generatedKeys.use { keys -> keys.next(); keys.getLong(1) }
        }
    } else {
        val (oldId, oldStudy) = old
        id = oldId
        outcome = if (oldStudy == study) SAME else CHANGED
        if (outcome == CHANGED) {
            conn.prepareStatement(
                "UPDATE study SET uri = ?, pmid = ?, doi = ?, title = ?, abstract = ?, journal = ?, published = ?, " +
                    "types = ?, mesh = ?, pmcid = ?, changed = ? WHERE id = ?",
            ).use { st ->
                bindStudy(st, study)
                st.setString(11, now.toString())
                st.setLong(12, oldId)
                st.executeUpdate()
            }
            if (study.retracted && !oldStudy.retracted) {
                conn.prepareStatement("UPDATE stream_study SET read = NULL WHERE study_id = ?").use { st ->
                    st.setLong(1, oldId)
                    st.executeUpdate()
                }
            }
        }
    }
    val linked = conn.prepareStatement("SELECT 1 FROM stream_study WHERE stream_id = ? AND study_id = ?").use { st ->
        st.setLong(1, stream.id)
        st.setLong(2, id)
        st.executeQuery().use { it.next() }
    }
    if (linked) {
        conn.prepareStatement("UPDATE stream_study SET not_seen_since = NULL WHERE stream_id = ? AND study_id = ?")
            .use { st ->
                st.setLong(1, stream.id)
                st.setLong(2, id)
                st.executeUpdate()
            }
    } else {
        // Read is the owner's, not a stream's: a study read in one stream stays read in a new one.
        conn.prepareStatement(
            "INSERT INTO stream_study (stream_id, study_id, first_seen, read) " +
                "VALUES (?, ?, ?, (SELECT MAX(read) FROM stream_study WHERE study_id = ?))",
        ).use { st ->
            st.setLong(1, stream.id)
            st.setLong(2, id)
            st.setString(3, now.toString())
            st.setLong(4, id)
            st.executeUpdate()
        }
    }
    // New is new to this stream; changed is a study it had that PubMed now describes differently.
    return if (linked) outcome else NEW
}

/** Marks the stream's studies that a whole run did not bring as not seen; nothing is deleted. */
private fun Store.notSeen(stream: Stream, seen: Set<String>, now: Instant): Int {
    val missing = conn.prepareStatement(
        "SELECT ss.study_id, s.uri FROM stream_study ss JOIN study s ON s.id = ss.study_id " +
            "WHERE ss.stream_id = ? AND ss.not_seen_since IS NULL",
    ).use { st ->
        st.setLong(1, stream.id)
        st.executeQuery().use { rs ->
            generateSequence { if (rs.next()) rs.getLong(1) to rs.getString(2) else null }
                .filter { it.second !in seen }
                .toList()
        }
    }
    conn.prepareStatement("UPDATE stream_study SET not_seen_since = ? WHERE stream_id = ? AND study_id = ?").use { st ->
        missing.forEach { (id, _) ->
            st.setString(1, now.toString())
            st.setLong(2, stream.id)
            st.setLong(3, id)
            st.executeUpdate()
        }
    }
    return missing.size
}

private fun Store.finished(stream: Stream, checkpoint: Instant?, now: Instant, failure: String?) {
    val sql = if (checkpoint != null) {
        "UPDATE stream SET last_run = ?, last_failure = ?, checkpoint = ? WHERE id = ?"
    } else {
        "UPDATE stream SET last_run = ?, last_failure = ? WHERE id = ?"
    }
    conn.prepareStatement(sql).use { st ->
        st.setString(1, now.toString())
        st.setString(2, failure)
        if (checkpoint != null) {
            st.setString(3, checkpoint.toString())
            st.setLong(4, stream.id)
        } else {
            st.setLong(3, stream.id)
        }
        st.executeUpdate()
    }
}

/**
 * Runs [stream]: what is new or changed since its last whole run, or all of its search when there
 * is no such run, when the importer cannot narrow, or when [whole] asks. The checkpoint moves only
 * after a run that ended without a failure. What came before a failure is kept.
 */
suspend fun Store.run(
    stream: Stream,
    importers: List<Importer<Study>>,
    now: () -> Instant,
    whole: Boolean = false,
): Run {
    val began = now()
    val importer = importers.firstOrNull { it.accepts(stream.search) }
        ?: throw StoreError("No importer takes the search of ${stream.name}: ${stream.search}")
    val narrowed = stream.checkpoint?.takeUnless { whole }?.let { (importer as? Narrows)?.since(stream.search, it) }
    val seen = mutableSetOf<String>()
    val tally = IntArray(3)
    conn.autoCommit = false
    try {
        importer.import(narrowed ?: stream.search).collect { study ->
            tally[keep(stream, study, now())]++
            seen += study.uri
            // Committed in pages, so a failure keeps all but the last few, which come again.
            if (seen.size % COMMIT_EVERY == 0) conn.commit()
        }
        val notSeen = if (narrowed == null) notSeen(stream, seen, now()) else 0
        finished(stream, checkpoint = began, now = now(), failure = null)
        conn.commit()
        return Run(seen.size, tally[NEW], tally[CHANGED], notSeen, whole = narrowed == null)
    } catch (e: Exception) {
        conn.commit()
        finished(stream, checkpoint = null, now = now(), failure = e.message ?: e.javaClass.simpleName)
        conn.commit()
        throw e
    } finally {
        conn.autoCommit = true
    }
}

private const val COMMIT_EVERY = 200

/**
 * The studies of one stream, or of all, that are unread ([all]: read ones too), in reading order by
 * kind of study; [everything] shows every kind, else only those of [Study.STRONG]. Each study once.
 */
fun Store.studies(stream: Stream?, all: Boolean, everything: Boolean): List<Seen> {
    val where = buildList {
        add("ss.not_seen_since IS NULL")
        if (stream != null) add("ss.stream_id = ?")
        if (!all) add("ss.read IS NULL")
    }.joinToString(" AND ")
    val rows = conn.prepareStatement(
        "SELECT s.*, MIN(ss.first_seen) AS seen, MAX(ss.read) AS read_at FROM study s " +
            "JOIN stream_study ss ON ss.study_id = s.id WHERE $where GROUP BY s.id",
    ).use { st ->
        if (stream != null) st.setLong(1, stream.id)
        st.executeQuery().use { rs ->
            generateSequence {
                if (!rs.next()) return@generateSequence null
                Seen(
                    id = rs.getLong("id"),
                    study = readStudy(rs),
                    firstSeen = Instant.parse(rs.getString("seen")),
                    read = rs.getString("read_at")?.let(Instant::parse),
                    changed = rs.getString("changed")?.let(Instant::parse),
                )
            }.toList()
        }
    }
    return rows
        .filter { everything || it.study.evidence != null || it.study.retracted }
        .sortedWith(
            compareBy<Seen>({ if (it.study.retracted) 0 else it.study.evidence ?: 9 }).thenByDescending { it.id },
        )
}

/** Marks these studies read, in every stream that has them. */
fun Store.markRead(ids: List<Long>, now: Instant) {
    conn.prepareStatement("UPDATE stream_study SET read = ? WHERE study_id = ? AND read IS NULL").use { st ->
        ids.forEach {
            st.setString(1, now.toString())
            st.setLong(2, it)
            st.executeUpdate()
        }
    }
}

/** A kept study by its number. */
fun Store.study(id: Long): Study? =
    conn.prepareStatement("SELECT * FROM study WHERE id = ?").use { st ->
        st.setLong(1, id)
        st.executeQuery().use { rs -> if (rs.next()) readStudy(rs) else null }
    }

private fun Store.studyAt(uri: String): Pair<Long, Study>? =
    conn.prepareStatement("SELECT * FROM study WHERE uri = ?").use { st ->
        st.setString(1, uri)
        st.executeQuery().use { rs -> if (rs.next()) rs.getLong("id") to readStudy(rs) else null }
    }

private fun bindStudy(st: java.sql.PreparedStatement, s: Study) {
    st.setString(1, s.uri)
    st.setString(2, s.pmid)
    st.setString(3, s.doi)
    st.setString(4, s.title)
    st.setString(5, s.abstract)
    st.setString(6, s.journal)
    st.setString(7, s.published)
    st.setString(8, s.types.joinToString("\n"))
    st.setString(9, s.mesh.joinToString("\n"))
    st.setString(10, s.pmcid)
}

private fun lines(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split("\n")

private fun readStudy(rs: ResultSet) = Study(
    uri = rs.getString("uri"),
    pmid = rs.getString("pmid"),
    doi = rs.getString("doi"),
    title = rs.getString("title"),
    abstract = rs.getString("abstract"),
    journal = rs.getString("journal"),
    published = rs.getString("published"),
    types = lines(rs.getString("types")),
    mesh = lines(rs.getString("mesh")),
    pmcid = rs.getString("pmcid"),
)

private fun readStream(rs: ResultSet) = Stream(
    id = rs.getLong("id"),
    name = rs.getString("name"),
    search = rs.getString("search"),
    created = Instant.parse(rs.getString("created")),
    checkpoint = rs.getString("checkpoint")?.let(Instant::parse),
    lastRun = rs.getString("last_run")?.let(Instant::parse),
    lastFailure = rs.getString("last_failure"),
)
