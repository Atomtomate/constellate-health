package constellate.health

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.NullableOption
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.path
import java.nio.file.Path
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException

fun main(args: Array<String>) {
    val env = System.getenv()
    supp(env, System.getProperty("user.home"), LocalDate::now, Instant::now) {
        PubMed(JdkHttp(), apiKey = env["NCBI_API_KEY"]?.trim()?.takeIf { it.isNotEmpty() })
    }.main(args)
}

/** The whole command, with what it reads from outside passed in, so tests can set it. */
fun supp(
    env: Map<String, String>,
    home: String,
    today: () -> LocalDate,
    now: () -> Instant = Instant::now,
    pubMed: () -> PubMed = { PubMed(JdkHttp()) },
): CliktCommand {
    val root = Supp(env, home, today, now, pubMed)
    val setting = { root.setting }
    return root.subcommands(
        Add(setting),
        ListCommand(setting),
        Stop(setting),
        Correct(setting),
        StreamCommand(setting),
        StudiesCommand(setting),
        StudyCommand(setting),
    )
}

/**
 * Where the store is when neither --db nor SUPP_DB says: under the XDG data folder, outside any
 * repository.
 */
fun defaultStorePath(env: Map<String, String>, home: String): Path {
    env["SUPP_DB"]?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
    // A relative XDG_DATA_HOME is ignored, as the XDG specification asks.
    val data = env["XDG_DATA_HOME"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }?.takeIf { it.isAbsolute }
        ?: Path.of(home, ".local", "share")
    return data.resolve("constellate-health").resolve("supplements.db")
}

internal class Setting(
    val store: Path,
    val today: () -> LocalDate,
    val now: () -> Instant,
    private val makePubMed: () -> PubMed,
) {
    val pubMed by lazy(makePubMed)

    /** The importers of studies, in the order they are asked. */
    val importers by lazy { listOf(PubMedImporter(pubMed)) }

    fun <T> withStore(block: (Store) -> T): T =
        try {
            Store.open(store).use(block)
        } catch (e: StoreError) {
            throw CliktError(e.message)
        } catch (e: SQLException) {
            throw CliktError("The store $store: ${e.message}")
        }
}

private class Supp(
    private val env: Map<String, String>,
    private val home: String,
    private val today: () -> LocalDate,
    private val now: () -> Instant,
    private val pubMed: () -> PubMed,
) : CliktCommand(name = "supp") {
    private val db by option("--db", metavar = "FILE", help = "The store; else SUPP_DB, else the XDG data folder")
        .path()

    override fun help(context: Context) =
        "The owner's supplements: the plan of what is taken, and an investigation stream of studies " +
            "per supplement. Both live only in the store, never in a repository."

    /** Set before any subcommand runs. */
    lateinit var setting: Setting

    override fun run() {
        setting = Setting(db ?: defaultStorePath(env, home), today, now, pubMed)
    }
}

private class Add(setting: () -> Setting) : CliktCommand(name = "add") {
    private val setting by lazy(setting)
    private val name by argument("NAME", help = "What it is")
    private val dose by option("--dose", help = "How much, as you would say it").required()
    private val timing by option("--when", help = "When it is taken").required()
    private val form by option("--form", help = "Capsule, powder, drops …")
    private val since by option("--since", metavar = "DATE", help = "Taken since, YYYY-MM-DD").date()
    private val why by option("--why", help = "What it is taken for")

    override fun help(context: Context) = "Add a supplement."

    override fun run() {
        val added = setting.withStore { it.add(NewSupplement(name, dose, timing, form, since, why)) }
        echo("Added #${added.id}: ${added.name}.")
    }
}

private class ListCommand(setting: () -> Setting) : CliktCommand(name = "list") {
    private val setting by lazy(setting)
    private val all by option("--all", help = "Stopped ones too").flag()

    override fun help(context: Context) = "List the current supplements."

    override fun run() {
        val rows = setting.withStore { it.list(includeStopped = all) }
        if (rows.isEmpty()) {
            echo(if (all) "No supplements yet." else "No current supplements. supp list --all shows stopped ones.")
        } else {
            echo(table(rows))
        }
    }
}

private class Stop(setting: () -> Setting) : CliktCommand(name = "stop") {
    private val setting by lazy(setting)
    private val id by argument("ID", help = "The supplement's number").long()
    private val on by option("--on", metavar = "DATE", help = "The day it stopped, YYYY-MM-DD; today if left out")
        .date()

    override fun help(context: Context) = "Record that a supplement was stopped. It stays in the list."

    override fun run() {
        val stopped = setting.withStore { it.stop(id, on ?: setting.today()) }
        echo("Stopped #${stopped.id}: ${stopped.name}, on ${stopped.until}.")
    }
}

private class Correct(setting: () -> Setting) : CliktCommand(name = "correct") {
    private val setting by lazy(setting)
    private val id by argument("ID", help = "The supplement's number").long()
    private val name by option("--name")
    private val dose by option("--dose")
    private val timing by option("--when")
    private val form by option("--form", help = "\"\" empties it").change()
    private val since by option("--since", metavar = "DATE", help = "\"\" empties it").changeDate()
    private val until by option("--until", metavar = "DATE", help = "\"\" empties it").changeDate()
    private val why by option("--why", help = "\"\" empties it").change()

    override fun help(context: Context) =
        "Correct a mistake in a supplement's entry. A new dose is a new entry: stop the old one, add the new."

    override fun run() {
        val c = Correction(name, dose, timing, form, since, until, why)
        if (c == Correction()) throw CliktError("Nothing to correct: name at least one field.")
        val fixed = setting.withStore { it.correct(id, c) }
        echo("Corrected #${fixed.id}: ${fixed.name}.")
    }
}

private fun parseDate(text: String): LocalDate? =
    try {
        LocalDate.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }

private fun NullableOption<String, String>.date() =
    convert("DATE") { parseDate(it) ?: fail("not a date of the form YYYY-MM-DD: $it") }

private fun NullableOption<String, String>.change() =
    convert { if (it.isEmpty()) Change.Clear else Change.Set(it) }

private fun NullableOption<String, String>.changeDate(): NullableOption<Change<LocalDate>, Change<LocalDate>> =
    convert("DATE") {
        if (it.isEmpty()) Change.Clear else Change.Set(parseDate(it) ?: fail("not a date of the form YYYY-MM-DD: $it"))
    }

/** The rows as a plain text table, columns as wide as their widest cell. */
fun table(rows: List<Supplement>): String {
    val header = listOf("Id", "Supplement", "Form", "Dose", "When", "Since", "Until", "Why")
    val cells = rows.map {
        listOf(
            "#${it.id}", it.name, it.form, it.dose, it.timing,
            it.since?.toString(), it.until?.toString(), it.why,
        ).map { cell -> cell ?: "-" }
    }
    val all = listOf(header) + cells
    val widths = header.indices.map { col -> all.maxOf { it[col].length } }
    return all.joinToString("\n") { line ->
        line.mapIndexed { col, cell -> cell.padEnd(widths[col]) }.joinToString("  ").trimEnd()
    }
}
