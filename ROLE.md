# The role of Health

Health holds the owner's own health matters: for now, the list of their supplements. The sections
are the [shared design](https://github.com/Atomtomate/constellate/blob/main/docs/design/README.md)'s.

## Holds

- A supplement the owner takes or took: what it is, its form, dose, when it is taken, since and
  until when, and why. Kept by `supp`, in its own store on the server, never in this repository.
- To come (the owner, 2026-12-26): facts and evidence about each supplement, health numbers, maybe
  medical files.

## Leaves to others

- Training, its sessions and the contacts who hear of them are Sports', which is parked and may be
  folded into Health.
- Who a person is, such as a doctor, is Contacts'. A date to be shown in the calendar is passed to
  Events, if ever.
- The list of things and their permanent ids is the knowledge base's.

## Offers

Nothing yet; it runs alone.

## Uses

Nothing yet.

## Must read

- [`general.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/general.md) and
  [`changes.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/changes.md): always.
- [`exchange.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/exchange.md): before
  anything goes to another project or comes from one.
- [`app-framework.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/app-framework.md)
  and [`hub.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/hub.md): before the
  first interface beyond the command line, or the first use of the framework.
- [`observability.md`](https://github.com/Atomtomate/constellate/blob/main/docs/design/observability.md):
  before Health first runs as a service.

## Follows

Follows the shared design up to change 4.

| Change | Here |
|---|---|
| 1 | Nothing names ADR-0006; this `ROLE.md` has every section |
| 2 | No Postgres: the store is a SQLite file of Health's own |
| 3 | Whether a supplement is a thing others may point to is open (below). If it is, `supp` keeps the permanent id beside its own number, in a field that may be empty; built once the knowledge base exists |
| 4 | The framework is not used yet; it is taken in as a pinned submodule when it first is |

## Open

- Who holds which health numbers, such as heart rate during training: Health or Sports.
- Whether Sports is folded into Health.
- Whether a supplement is a thing others point to, and so gets a permanent id.
- What Health would ever offer over the exchange, since all of it is personal.
