# Constellate health

The health project of [Constellate](https://github.com/Atomtomate/constellate), its owner's
personal system. What there is so far: `supp`, a small command-line program on the owner's server
that keeps their list of supplements.

**This repository is public and holds no health data.** The list lives only in `supp`'s own
store, a file on the server outside any repository. See [`CLAUDE.md`](CLAUDE.md), "Nothing private
in here".

## Purpose (the owner, 2026-12-26)

| # | Part | Status |
|---|---|---|
| 1 | A database of the owner's supplements | **now: the list**, kept by `supp` |
| 1.1 | Scientific facts about each one | later |
| 1.2 | Routine automatic searches for new evidence (PubMed, examine.com and the like) | later |
| 1.3 | The evidence presented in an accessible form | later |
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
cd ~/constellate-health/cli && ./gradlew --no-daemon installDist
mkdir -p ~/.local/bin && ln -sf ~/constellate-health/cli/build/install/supp/bin/supp ~/.local/bin/supp
```

To update: `cd ~/constellate-health && git pull && cd cli && ./gradlew --no-daemon installDist`.
`--no-daemon`, and the Kotlin compiler running inside the build (`cli/gradle.properties`), leave
nothing running in the server's memory once the build is done.
How it is set up on the owner's server, and backed up, is asked of the operations session.

## Where things are

| Path | What |
|---|---|
| `ROLE.md` | What this project holds, and what it leaves to the others |
| `cli/` | `supp`: its code (`src/main`) and tests (`src/test`); `./gradlew test` |
| `.github/workflows/cli.yml` | The tests, on every pull request |
