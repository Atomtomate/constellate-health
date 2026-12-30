# Constellate health

The health project of [Constellate](https://github.com/Atomtomate/constellate). What there is so
far: `supp`, the command-line program that keeps the owner's plan of supplements, and an
investigation stream of studies per supplement. What this project
holds and leaves to the others: [`ROLE.md`](ROLE.md); every session reads it.

## Nothing private in here

This repository is public. No real supplement, dose, health number, diagnosis or medical file of
the owner's goes into a file, a commit, a pull request, an issue or a test: examples are invented,
and the real data lives only in the running program's own store, on the owner's server. No session
ids or links to sessions either, the line a tool adds under a commit or a pull request aside. A
decision of the owner's is written as the decision and its date, never in their own sentences.

## Working agreement

- **In scope now: the plan (the list of supplements taken) and the investigation streams.** Build
  nothing more until the owner asks.
- **Ask before a major decision**: one that is expensive to reverse, changes a rule here, or
  contradicts Constellate's decisions. Every question comes with options and a recommendation; at
  most three questions at a time, in short messages.
- **Diagrams and tables over paragraphs.**
- **A branch per task, a draft pull request at its end, never a commit to `main`.**
- **The owner's decisions are written as theirs**, paraphrased and dated. What a session worked out
  is marked as the session's.
- **Ids are stable and never reused.**
- What this project needs on the owner's server or PC is asked of the operations session for all
  projects.

## Decisions

One line each, dated.

- Health is a project of its own, with this repository (the owner, 2026-12-26).
- Its purpose is in [`README.md`](README.md); only the list of supplements is wanted now (the owner,
  2026-12-26).
- A repository holds a self-contained piece of code, not a collection of notes (the owner,
  2026-12-27).
- This repository stays public, because the health data is not saved in it (the owner, 2026-12-27).
- The list is kept by a small command-line program that runs on the owner's server (the owner,
  2026-12-27).
- It is written in Kotlin, as the shared design makes the default (the owner, 2026-12-27).
- What every project of Constellate shares binds this one: the decisions of the
  [general design](https://github.com/Atomtomate/constellate/blob/main/docs/design/general.md) (the
  owner, 2026-12-27).
- The owner's server and PC have an operations session of their own (the owner, 2026-12-27).
- Each supplement gets an investigation stream of its own: added once, then its studies are
  fetched, parsed and stored periodically and shown to the owner. The plan of what they take is
  kept apart from it (the owner, 2026-12-30).
- Bringing studies in is an instance of the framework's importer, and the shared importer is kept
  as coherent as possible for every app, worked out with the framework's and Music's sessions (the
  owner, 2026-12-30).
- "Only what is new" (`Narrows.since`) stays in Health; the framework's importer gets clearer wording
  only, with no change to its signatures (the owner, 2026-12-30).
- Later, an agent reads each study and extracts pieces of information, such as group size, design
  and outcome, saved per study. Which pieces is not fixed in advance; the design keeps room for it
  now (the owner, 2026-12-30). Here so far: each study keeps its PubMed Central number, the way to
  its full text.

Worked out by the first session (2026-12-27), for the owner to confirm or correct:

- The store is one SQLite file outside any repository; `supp` refuses one inside a git work tree.
- Nothing is deleted. A stopped supplement keeps its row and its end date; a new dose is a new
  entry, and `correct` is only for mistakes.
- The command line is [Clikt](https://ajalt.github.io/clikt/): an existing solution over an
  invented one.

Worked out by the session of 2026-12-30, for the owner to confirm or correct:

- Studies come from PubMed first, through NCBI's E-utilities; a stream's search is a PubMed search
  page. examine.com is not read: it has no public interface and its terms forbid scraping.
- Every study a search finds is kept. Meta-analyses, systematic reviews and randomised trials are
  shown by default, retracted studies always, the rest with `--everything`.
- They are shown in the terminal first, by `supp studies`.
- A request to NCBI names the tool `constellate-health` and nobody's email. An API key may come from
  `NCBI_API_KEY` on the server.

## Where things are

| Path | What |
|---|---|
| `ROLE.md` | What this project holds, and what it leaves to the others |
| `cli/` | `supp`: code, tests (`./gradlew test`), build |
| `framework/` | The framework, a submodule pinned to a commit: its importer contract. Changed there, never here |
| `.github/workflows/cli.yml` | The tests, on every pull request |

## Style

Kotlin, lines wrapped at 120 columns. Tests name what they check in a sentence.
