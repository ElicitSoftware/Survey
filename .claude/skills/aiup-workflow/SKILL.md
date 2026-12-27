---
name: aiup-workflow
description: The order of the AI Unified Process skills in this repository (/requirements, /entity-model, /use-case-diagram, /use-case-spec, /reverse-engineer) and which artifact under docs/ each one writes. Use when a change adds or alters specified behavior, before touching docs/requirements.md, docs/use_cases.puml or docs/use_cases/.
---

# AIUP workflow

The `aiup-core` plugin provides the methodology skills. Run them roughly in this order; review and
hand-edit each artifact before continuing.

1. `/requirements` — generates `docs/requirements.md` from `docs/vision.md`.
2. `/entity-model` — produces a Mermaid ER diagram and attribute tables (`docs/entity_model.md`).
3. `/use-case-diagram` — creates a PlantUML diagram with stable UC IDs (`docs/use_cases.puml`).
4. `/use-case-spec UC-XXX` — writes detailed per-use-case specifications (`docs/use_cases/`).
5. *(implementation + tests — stack-specific; we are not using `aiup-vaadin-jooq` because this project uses Hibernate/Panache, not jOOQ.)*

`/reverse-engineer` recovers AIUP artifacts from existing source. This codebase predates AIUP adoption and its artifacts under `docs/` were recovered that way; run it again only for code that still has no artifact.

Re-run upstream skills when requirements change so downstream artifacts (entity model, use-case
specs) stay consistent.
