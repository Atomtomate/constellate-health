package constellate.health

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Every record here is invented: nothing of the owner's goes into this repository.
class StudyXmlTest {
    @Test
    fun `labelled abstracts, a DOI only in the article and a MEDLINE date are read`() {
        val xml = """
            <PubmedArticleSet><PubmedArticle><MedlineCitation><PMID>4001</PMID><Article>
            <Journal><JournalIssue><PubDate><MedlineDate>2025 Winter-Spring</MedlineDate></PubDate></JournalIssue>
            <Title>Invented Quarterly</Title></Journal>
            <ArticleTitle>Fictolin  in
              mice<sup>2</sup></ArticleTitle>
            <ELocationID EIdType="pii">X1</ELocationID><ELocationID EIdType="doi">10.0000/ABC</ELocationID>
            <Abstract><AbstractText Label="BACKGROUND">Why.</AbstractText>
            <AbstractText Label="RESULTS">What.</AbstractText></Abstract>
            <PublicationTypeList><PublicationType>Meta-Analysis</PublicationType></PublicationTypeList>
            </Article></MedlineCitation><PubmedData><ArticleIdList>
            <ArticleId IdType="pubmed">4001</ArticleId></ArticleIdList></PubmedData>
            </PubmedArticle></PubmedArticleSet>
        """.trimIndent()
        val study = studiesIn(xml).single()
        assertEquals("Fictolin in mice2", study.title)
        assertEquals("10.0000/abc", study.doi)
        assertEquals("2025 Winter-Spring", study.published)
        assertEquals("BACKGROUND: Why.\n\nRESULTS: What.", study.abstract)
        assertEquals(1, study.evidence)
        assertFalse(study.retracted)
    }

    @Test
    fun `a book chapter is taken too`() {
        val xml = """
            <PubmedArticleSet><PubmedBookArticle><BookDocument><PMID>5001</PMID>
            <Book><BookTitle>The Invented Handbook</BookTitle><PubDate><Year>2024</Year></PubDate></Book>
            <ArticleTitle>Inventium</ArticleTitle></BookDocument></PubmedBookArticle></PubmedArticleSet>
        """.trimIndent()
        val study = studiesIn(xml).single()
        assertEquals("https://pubmed.ncbi.nlm.nih.gov/5001/", study.uri)
        assertEquals("Inventium", study.title)
        assertEquals("The Invented Handbook", study.journal)
        assertEquals(listOf("Book Chapter"), study.types)
    }

    @Test
    fun `an outside entity in an answer is not fetched`() {
        val secret = kotlin.io.path.createTempFile("secret", ".txt").toFile().apply { writeText("SECRET") }
        try {
            val xml = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "${secret.toURI()}">]>""" +
                "<PubmedArticleSet><PubmedArticle><MedlineCitation><PMID>6001</PMID>" +
                "<Article><ArticleTitle>&e;</ArticleTitle>" +
                "</Article></MedlineCitation></PubmedArticle></PubmedArticleSet>"
            val title = runCatching { studiesIn(xml).single().title }.getOrDefault("")
            assertFalse("SECRET" in title, title)
        } finally {
            secret.delete()
        }
    }

    @Test
    fun `retracted studies say so`() {
        val record = Record("7001", types = listOf("Journal Article", Study.RETRACTED))
        val study = studiesIn(FakePubMed.articles(listOf(record))).single()
        assertTrue(study.retracted)
    }

    @Test
    fun `a study's PubMed Central number is kept, for its full text later`() {
        val records = listOf(Record("8001", pmcid = "PMC0000001"), Record("8002"))
        assertEquals(listOf("PMC0000001", null), studiesIn(FakePubMed.articles(records)).map { it.pmcid })
    }
}
