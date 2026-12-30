package constellate.health

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import java.io.IOException
import kotlinx.coroutines.runBlocking

/** About 33 KB a record as PubMed sends it, measured on 2026-12-30. */
private const val KB_PER_RECORD = 33

internal class StreamCommand(setting: () -> Setting) : CliktCommand(name = "stream") {
    init {
        subcommands(StreamAdd(setting), StreamList(setting), StreamFetch(setting))
    }

    override fun help(context: Context) =
        "The investigation streams: one standing search on the studies per supplement."

    override fun run() = Unit
}

private class StreamAdd(setting: () -> Setting) : CliktCommand(name = "add") {
    private val setting by lazy(setting)
    private val name by argument("NAME", help = "The stream's name, such as the supplement's")
    private val search by argument(
        "SEARCH",
        help = "A PubMed search: its page's address, or what you would type into PubMed; the name if left out",
    ).optional()
    private val from by option("--from", metavar = "YEAR", help = "Only studies published from this year on").int()

    override fun help(context: Context) =
        "Add a stream. It says how many studies the search finds; supp stream fetch then brings them."

    override fun run() {
        val asked = (search ?: name).trim()
        var term = if (asked.startsWith("http")) {
            PubMedImporter.termOf(asked)
                ?: throw CliktError(
                    "Not a PubMed search page, or one with PubMed's side filters: put them into the search itself.",
                )
        } else {
            asked
        }
        from?.let { term = "($term) AND (\"$it\"[dp] : \"3000\"[dp])" }
        val address = PubMedImporter.searchPage(term)
        val count = try {
            runBlocking { setting.pubMed.count(term) }
        } catch (e: IOException) {
            throw CliktError("PubMed could not be asked: ${e.message}")
        }
        val stream = setting.withStore { it.addStream(name, address, setting.now()) }
        echo("Added stream ${stream.name}: PubMed finds $count studies for $term")
        when {
            count == 0 -> echo("Nothing matches: is the search spelled right?")
            else -> echo("The first supp stream fetch brings them all, about ${mb(count)} MB to download.")
        }
    }
}

private class StreamList(setting: () -> Setting) : CliktCommand(name = "list") {
    private val setting by lazy(setting)

    override fun help(context: Context) = "List the streams."

    override fun run() {
        val rows = setting.withStore { store -> store.streams().map { it to store.counts(it) } }
        if (rows.isEmpty()) {
            echo("No streams yet. supp stream add NAME adds one.")
            return
        }
        rows.forEach { (s, counts) ->
            val last = s.lastRun?.let { "last run ${it.toString().take(16).replace('T', ' ')}" } ?: "never run"
            echo("${s.name}: ${counts.first} studies, ${counts.second} unread, $last")
            echo("  ${PubMedImporter.termOf(s.search) ?: s.search}")
            s.lastFailure?.let { echo("  Last run failed: $it") }
        }
    }
}

private class StreamFetch(setting: () -> Setting) : CliktCommand(name = "fetch") {
    private val setting by lazy(setting)
    private val name by argument("NAME", help = "One stream; all if left out").optional()
    private val whole by option("--whole", help = "The whole search, not only what is new").flag()

    override fun help(context: Context) =
        "Bring what is new or changed in each stream since its last run; the whole search the first time."

    override fun run() {
        var failed = false
        setting.withStore { store ->
            val streams = name?.let { listOf(store.stream(it) ?: throw StoreError("There is no stream called $it.")) }
                ?: store.streams()
            if (streams.isEmpty()) echo("No streams yet. supp stream add NAME adds one.")
            for (stream in streams) {
                try {
                    val run = runBlocking { store.run(stream, setting.importers, setting.now, whole) }
                    val kind = if (run.whole) "whole search" else "new and changed"
                    val gone = if (run.notSeen > 0) ", ${run.notSeen} no longer found" else ""
                    echo("${stream.name} ($kind): ${run.came} came, ${run.new} new, ${run.changed} changed$gone.")
                } catch (e: StoreError) {
                    throw e
                } catch (e: Exception) {
                    // One stream failing does not stop the others; the failure is kept with it.
                    failed = true
                    val why = e.message ?: e.javaClass.simpleName
                    echo("${stream.name}: failed, $why. What came is kept; the next run asks again.", err = true)
                }
            }
        }
        if (failed) throw ProgramResult(1)
    }
}

internal class StudiesCommand(setting: () -> Setting) : CliktCommand(name = "studies") {
    private val setting by lazy(setting)
    private val name by argument("STREAM", help = "One stream; all if left out").optional()
    private val everything by option(
        "--everything",
        help = "Every kind of study, not only meta-analyses, systematic reviews and randomised trials",
    ).flag()
    private val all by option("--all", help = "Read ones too").flag()
    private val keep by option("--keep", help = "Leave them unread").flag()

    override fun help(context: Context) =
        "The studies you have not read yet, strongest evidence first: meta-analyses and systematic reviews, then " +
            "randomised trials. Retracted ones are always shown. Listed means read, unless --keep."

    override fun run() {
        val rows = setting.withStore { store ->
            val stream = name?.let { store.stream(it) ?: throw StoreError("There is no stream called $it.") }
            store.studies(stream, all, everything).also { if (!keep) store.markRead(it.map(Seen::id), setting.now()) }
        }
        if (rows.isEmpty()) {
            val rest = if (everything) "" else " of the strongest kinds. --everything shows the rest"
            echo("Nothing unread$rest.")
            return
        }
        rows.forEach { echo(line(it)) }
        echo("supp study ID shows one with its abstract.")
    }

    private fun line(seen: Seen): String {
        val s = seen.study
        val kind = when {
            s.retracted -> "RETRACTED"
            s.evidence == 1 -> s.types.first { Study.STRONG[it] == 1 }.lowercase()
            s.evidence == 2 -> "randomised trial"
            else -> s.types.firstOrNull { it != "Journal Article" }?.lowercase() ?: "article"
        }
        val where = listOfNotNull(s.published, s.journal).joinToString(", ")
        return "#${seen.id}  $kind  ${s.title}\n      $where  ${s.uri}"
    }
}

internal class StudyCommand(setting: () -> Setting) : CliktCommand(name = "study") {
    private val setting by lazy(setting)
    private val id by argument("ID", help = "The study's number, as supp studies shows it").long()

    override fun help(context: Context) = "Show one study with its abstract."

    override fun run() {
        val s = setting.withStore { it.study(id) } ?: throw CliktError("There is no study #$id.")
        echo(s.title)
        echo(listOfNotNull(s.published, s.journal).joinToString(", "))
        echo(s.types.joinToString(", "))
        if (s.retracted) echo("RETRACTED")
        echo(s.uri + (s.doi?.let { "  https://doi.org/$it" } ?: ""))
        echo()
        echo(s.abstract ?: "(no abstract)")
    }
}

private fun mb(count: Int) = maxOf(1, count * KB_PER_RECORD / 1024)
