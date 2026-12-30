# Constellate health

The health project of [Constellate](https://github.com/Atomtomate/constellate), its owner's
personal system. What there is so far: `supp`, a small command-line program on the owner's server
that keeps their plan of supplements, and an investigation stream of studies per supplement.

**This repository is public and holds no health data.** The plan and the streams live only in
`supp`'s own store, a file on the server outside any repository. See [`CLAUDE.md`](CLAUDE.md), "Nothing private
in here".

## Purpose (the owner, 2026-12-26)

| # | Part | Status |
|---|---|---|
| 1 | A database of the owner's supplements | **now**: the plan, kept by `supp` |
| 1.1 | Scientific facts about each one | later |
| 1.2 | Routine automatic searches for new evidence (PubMed, examine.com and the like) | **now**: a stream per supplement (the owner, 2026-12-30); PubMed first (the session's proposal) |
| 1.3 | The evidence presented in an accessible form | **now, first form**: `supp studies` in the terminal (the session's proposal) |
| 2 | Tracking health numbers (Google Fit or similar) | later |
| 3 | Maybe medical files | maybe later |

## Boundaries

```
              health numbers
 health  <---------------------->  sports
 supplements, evidence,             (training; parked, may be
 numbers, medical files              folded into health)
```

What Health holds and leaves to the others: [`ROLE.md`](ROLE.md).

## `supp`

```
 supp add Inventium --dose "2 drops" --when "with breakfast" [--form drops] [--since 2026-01-05] [--why "..."]
 supp list [--all]                 current ones; --all adds the stopped ones
 supp stop 3 [--on 2026-06-15]     stopped today, or on that day; it stays in the list
 supp correct 3 --dose "3 drops"   a mistake in an entry; "" empties an optional field
```

(Inventium is invented, like every example here.)

### Investigation streams

```
 supp stream add inventium [SEARCH] [--from 2015]   a stream: a name and a PubMed search
        │                                           (the name itself if SEARCH is left out)
        ▼
 supp stream fetch [NAME] [--whole]   ──►  PubMed (E-utilities)  ──►  the store
   the first time: the whole search;        every study, parsed:      once per study,
   then what PubMed took in or revised      title, abstract, journal, however many
   since the last run, retractions too      date, kinds, MeSH         streams find it
        │
        ▼
 supp studies [NAME] [--everything] [--all] [--keep]   unread; meta-analyses, reviews, trials first
 supp study 12                                         one study with its abstract
 supp stream list                                      the streams, their counts and last runs
 supp stream correct NAME [--name …] [--search …]       a mistake in a stream; a new search is fetched whole
```

| Rule | Why |
|---|---|
| SEARCH is what you would type into PubMed, or its search page's address. PubMed's side filters are refused: put them into the search | They are not part of the search's address, so they would be lost |
| A search PubMed finds nothing for is not added, unless `--anyway` | It is most likely mistyped |
| Listing studies marks them read, in every stream; `--keep` leaves them unread, `--all` shows read ones too | "What is new" means new to you |
| Every study the search finds is kept; `supp studies` shows meta-analyses, systematic reviews and randomised trials, `--everything` the rest | PubMed adds a study's kinds weeks after the study; filtering when you read misses none |
| The order is by kind of study only | A kind says nothing about a study's quality: a weak meta-analysis comes before a sound trial |
| A study retracted later is shown again, marked RETRACTED | You may have read it before |
| A run that fails keeps what came and says why in `supp stream list`; the next run asks for the same again | Nothing is lost, nothing counted twice |
| A whole run (`--whole`) marks what the search no longer finds; nothing is deleted | Only a whole search can tell |

`PubMedImporter` is an instance of the framework's `Importer`. "Only what is new" is Health's own
`Narrows`; the framework's importer stays as it is (the owner, 2026-12-30).

| Rule | Why |
|---|---|
| Ids are numbers, never given out twice | Something may point to an entry later |
| Nothing is deleted; a stopped supplement keeps its row with its end date | The history is part of the list |
| A new dose is a new entry: stop the old one, add the new | `correct` is for mistakes, so the history stays true |

### Where the list is

One SQLite file, readable by its owner only, at the first of:

| Place | Set by |
|---|---|
| `--db FILE` | The command line |
| `$SUPP_DB` | The environment |
| `$XDG_DATA_HOME/constellate-health/supplements.db` | The environment |
| `~/.local/share/constellate-health/supplements.db` | Nothing: the default |

`--db` comes before the command: `supp --db FILE list`. `supp` refuses a store inside a git
repository, links followed, so the list cannot be committed by accident.

### On the server

It needs a JDK 21, and a UTF-8 locale (`LANG=C.UTF-8`), or `supp` refuses letters such as ö
rather than store them broken. Once:

```bash
git clone https://github.com/Atomtomate/constellate-health.git ~/constellate-health
cd ~/constellate-health && git submodule update --init framework
cd cli && ./gradlew --no-daemon installDist
mkdir -p ~/.local/bin && ln -sf ~/constellate-health/cli/build/install/supp/bin/supp ~/.local/bin/supp
```

To update: `cd ~/constellate-health && git pull && git submodule update --init framework && cd cli &&
./gradlew --no-daemon installDist`. Not `--recursive`: the framework's own submodules are private.

The streams are fetched by `supp stream fetch`, once a week from cron. An NCBI API key in
`NCBI_API_KEY` lets it ask ten times a second instead of three; it is optional.
`--no-daemon`, and the Kotlin compiler running inside the build (`cli/gradle.properties`), leave
nothing running in the server's memory once the build is done.
How it is set up on the owner's server, and backed up, is asked of the operations session.

## Where things are

| Path | What |
|---|---|
| `ROLE.md` | What this project holds, and what it leaves to the others |
| `cli/` | `supp`: its code (`src/main`) and tests (`src/test`); `./gradlew test` |
| `framework/` | The framework, a submodule pinned to a commit: the importers' contract |
| `.github/workflows/cli.yml` | The tests, on every pull request |
