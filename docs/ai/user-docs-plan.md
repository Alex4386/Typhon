# Plan for the user docs

This note may be out of date. The source and the owner's latest word come first.

Nothing under `docs/` (outside `docs/ai/`) is to be written yet. This note only records what
the user docs should become when they are rewritten for v1.

## Purpose

The user docs are a guide for server admins and players, as the existing guide in
`.github/docs/` is.

- `DOCS.md` is the index.
- Topic pages say what a feature does and which command drives it, with pictures.
- Tips pages are short recipes.
- The `experience/` pages walk through what a player sees before, during and after an eruption.

## Vanilla first, mod on top

- Everything can be experienced with a vanilla client: a Paper server with the plugin is enough.
- Players who want a more intense experience install the Fabric mod.
- The mod is optional. No page may read as if it were required.
- Each topic page describes the vanilla experience first, then what the mod adds.
- The mod alone runs the whole simulation in single-player. The installation page says so.
- Describe only what works at the time of writing. Mod rendering is mostly not built yet.

## Open points

- Where the user docs live: `.github/docs/` today. Moving them to `docs/` is not decided.
- The legacy `.github/docs/ai/` notes are removed and are not coming back.
- The design notes of finished v1 stages live here (`foundation-design.md`, `subsurface-design.md`).
