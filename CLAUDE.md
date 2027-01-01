# ElicitSurvey Survey — Claude / AIUP Context

This project follows the **AI Unified Process (AIUP)**
([unifiedprocess.ai](https://unifiedprocess.ai/)). Treat the artifacts under
`docs/` as the source of truth for *what* this system is supposed to do; the
code under `src/` is the implementation that AIUP regenerates and refactors
around them.

## Stack

- Java 25, Quarkus 3.40.2.1 LTS, Maven build
- Vaadin 25.4.0 (Flow, server-side UI)
- Hibernate ORM with Panache (JPA) — **not jOOQ**
- PostgreSQL (Flyway migrations under `src/main/resources/db/migration`)
- OpenTelemetry (see `guides/OPENTELEMETRY_SETUP.md`, `guides/METRICS_GUIDE.md`)

## Tools

Use the configured MCP servers and their skills instead of raw Maven, web search, or recalled API
knowledge. This is an **existing project**: start with `quarkus_update` and `quarkus_skills`, run
tests through the Dev MCP tools, and never `mvn clean` while dev mode is running. Dev mode is the
`.run/Survey.run.xml` run configuration (`execute_run_configuration` on the `idea` MCP server); when
the project is open in the IDE, prefer its symbol, inspection, refactoring and database tools
over grep-and-edit.

## Git

- `main` changes only through a pull request whose CI check passed (`V3` is frozen). Branch from
  `main` as `<type>/<issue>-<slug>`; never set the hook's `SURVEY_ALLOW_PROTECTED` override
  yourself.
- Never append a `Co-Authored-By: Claude` (or similar AI co-author) trailer to
  commit messages.

## Working Agreements

- Re-run upstream skills when requirements change so downstream artifacts
  (entity model, use-case specs) stay consistent.
- Tests must be traceable to a use case — reference the `UC-XXX` ID in test
  names or comments.
- Data access is Hibernate/Panache; do not mix in jOOQ-specific patterns.
- Do not regenerate code that bypasses Vaadin component APIs (accessibility).

## Where the Rest Lives

- Vision: `docs/vision.md`; requirements, entity model and use cases beside it.
- `.claude/rules/` (loaded when matching files are touched): `quarkus.md` (`src/`, `pom.xml`),
  `vaadin.md` (the `flow` packages, frontend, CSS), `tests.md` (`src/test/`).
- Skill `aiup-workflow`: the order of the AIUP skills and what each writes.
- `AGENTS.md`: the Quarkus agent instructions in full.
