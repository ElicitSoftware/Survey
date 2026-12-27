---
paths:
  - "src/**"
  - "pom.xml"
---

# Quarkus: use the `quarkus-agent` MCP tools, not raw Maven

This is an **existing project**: start with `quarkus_update`, then `quarkus_skills` for every
extension you are about to touch; never `quarkus_create`.

- **Extension first.** Before writing code for a capability, search for a Quarkus extension that
  provides it (`quarkus_searchDocs`, `quarkus_searchTools query='extension'`). When several match,
  present them with a recommended default and wait for the choice; never pick silently and never
  hand-code what an extension provides.
- Look up Quarkus configuration and APIs with `quarkus_searchDocs`, not Context7 or web search.
- Manage dev mode with `quarkus_start` / `quarkus_stop` / `quarkus_status` / `quarkus_logs`.
  Reload after code changes via `quarkus_callTool` → `devui-logstream_forceRestart`; do a full
  stop/start after any `pom.xml` change (a force restart does not re-resolve dependencies).
- Run tests through `quarkus_callTool` → `devui-testing_runTests` (or `devui-testing_runTest` with
  a class name), not `mvn test`. **Never `mvn clean` while dev mode is running.** A test runner
  stuck on "Tests already in progress" needs a full stop/start.
- `quarkus_searchTools` lists the Dev MCP tools on the running app; re-run it after adding or
  removing an extension.
- On a failure, read `devui-exceptions_getLastException` first, fix, then
  `devui-exceptions_clearLastException`; use `quarkus_logs` for wider context.
- Use `%dev.` and `%test.` profile prefixes for dev and test configuration.

The full text of these rules is in `AGENTS.md`.
