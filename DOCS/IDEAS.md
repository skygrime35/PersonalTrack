# IDEAS — PersonalTrack (product backlog)

> **Convention**: this file holds **product ideas** — features nobody committed to, shapes worth
> exploring, "one day maybe". It is not a debt register: anything that is a known defect,
> shortcut or missing piece of an existing feature goes to `TODO.md` at the root, which owns the
> immutable `§N` numbering referenced from the code.
>
> One idea = one bullet: a line of intent plus, when it matters, the constraint that makes it
> non-trivial. An accepted idea leaves this file — it becomes a `TODO.md` entry or an ADR, never
> a plan in two places.
>
> The absolute guardrails still apply to anything written here: on-device data only, no extra
> network endpoint, no emoji.

## Recording

_(empty)_

## Map and offline

- **Dashed joins across recording holes.** Since the fix after 0.21.0 a trip is drawn as one continuous line, a
  solid straight join across every segment break (`map/TrackGeometry.kt`). A dashed style for the
  joins (a second line layer per renderer filtered on a feature property, unless the MapLibre Native
  version in use supports a data-driven `line-dasharray`) would show where no fix was recorded without leaving empty
  space. Not done then: four renderers to wire, none JVM-testable.

## Stats and exploration

_(empty)_

## Data, GPX and backup

_(empty)_

## App and UX

_(empty)_
