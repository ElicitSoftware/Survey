---
paths:
  - "src/test/**"
---

# Tests

- Every test is traceable to a use case: reference the `UC-XXX` ID (and the `BR-XXX` ID where one
  applies) in the test name or a comment.
- Run tests through the Quarkus Dev MCP tools (`devui-testing_runTests`, `devui-testing_runTest`),
  not `mvn test`; see `quarkus.md`.
- Use `@QuarkusTest` for integration tests; Dev Services starts the backing services.
