package constellate.health

import constellate.framework.Item
import java.time.Instant

/**
 * One study as PubMed describes it. Equal to another when PubMed says the same of both: the time
 * PubMed last touched the record is left out, so a record that NLM only re-files stays equal.
 */
data class Study(
    /**
     * The study's page on PubMed, its address there; PubMed keeps a PMID for good. A DOI is never
     * used for it.
     */
    override val uri: String,
    val pmid: String,
    val doi: String?,
    val title: String,
    val abstract: String?,
    val journal: String?,
    /** As PubMed gives it, such as "2026 Dec 01" or "2025 Winter". */
    val published: String?,
    /** PubMed's publication types, such as "Randomized Controlled Trial". */
    val types: List<String>,
    /** The MeSH headings, such as "Humans". They come weeks after the record. */
    val mesh: List<String>,
    /**
     * Its number in PubMed Central, such as "PMC1234567", when PMC holds the full text: the way to
     * fetch that text later, for extraction.
     */
    val pmcid: String? = null,
) : Item {
    val retracted: Boolean get() = RETRACTED in types

    /**
     * Where its kind of study comes in the reading order, 1 first; null for any other kind. The kind
     * says nothing about the study's quality.
     */
    val evidence: Int? get() = STRONG.entries.firstOrNull { it.key in types }?.value

    companion object {
        const val RETRACTED = "Retracted Publication"

        /** The kinds shown by default, in reading order. */
        val STRONG = linkedMapOf(
            "Meta-Analysis" to 1,
            "Systematic Review" to 1,
            "Randomized Controlled Trial" to 2,
        )

        fun page(pmid: String) = "https://pubmed.ncbi.nlm.nih.gov/$pmid/"
    }
}

/**
 * An importer that can narrow an address to what its source added or changed lately. Health's own:
 * the framework's importer stays as it is (the owner, 2026-12-30).
 */
interface Narrows {
    /**
     * An address, of a kind the importer accepts, of at least each thing at [uri] that the source
     * added or changed at [time] or later; null when it has no narrower one. Asks no one.
     *
     * More is allowed, never less: what the caller already has may come again. The importer adds
     * the margin its source's clock and delays need. Importing the narrower address is whole for
     * that address alone.
     */
    fun since(uri: String, time: Instant): String?
}
