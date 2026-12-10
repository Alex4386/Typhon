# Writing docs

Two kinds of docs live in a project: ones for people, and notes for agents.

## README and `docs/`

`README.md` and `docs/*.md` are read by humans. Write them the way the README is written: short
and plain, only what someone needs to set up and use the project.

- No dumps of internals.
- No list of every edge case.
- Nothing the code already says.

## `docs/ai/`

Handovers, context for the next session, how a part works: these go in `docs/ai/`.

Anything about the design (architecture, where things live, how parts talk) changes often. So:

- Say at the top of the note that it may be out of date, and that the source comes first.
- Read the source before acting on a note.

People review these notes too, so they must be readable.

- No one-line walls of text. Use short sentences, line breaks, headings and lists.
- No minified junk. A reviewer should be able to spot where a note disagrees with the design.

## Headings and tone

Docs are not a product. Do not sell or advertise anything, in the README or anywhere else.

- No marketing headings like "How it works", "Why X?" or "My decision".
- Add a heading only where the content changes to a different topic, and name it after that
  topic.

## Where things are in this repository

- User docs: `README.md`, `DOCS.md` and `.github/docs/`.
- Design notes of the v1 stages are in `docs/v1/` for now. They are agent notes in the sense
  above and move to `docs/ai/` when the stage that is being worked on is finished. Do not move
  them while a stage is in progress.
