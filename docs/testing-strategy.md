# Testing strategy

**Status:** Agreed 2026-11-19. Binding for every feature and task.

## Rules

1. **Integration first.** Test through the public API (REST Assured) against the real application and a real PostgreSQL (Testcontainers). Cover the success path and the failure paths of every behavior this way.
2. **Test data is JSON files.** Flows and other documents live as readable, pretty-printed files under `src/test/resources` (e.g. `flows/`, `flows/invalid/`) and are loaded by file name. No JSON assembled in code or built with string templates.
3. **Each test arranges its own data.** It inserts the data it needs into the database, runs, asserts, and removes the data in `@AfterEach`. Liquibase changelogs contain schema only; no test changelog and no seed data.
4. **Edge cases stay integration.** Cases such as an expired session JWT or a replayed step history are set up in the test (an already expired token, extra SQL), not with a unit test.
5. **Variations are parameterized.** One `@ParameterizedTest` over fixture files or inputs, not one near-identical test per case.
6. **No overlap.** Before adding a test, check that no existing test already gives the same assurance. A behavior is asserted once, at the highest level that can reach it.
7. **Unit tests are the exception.** Only for behavior that cannot be reached end to end (for example, blocked by a database constraint). Each one lives in its own small class, named after the use case, e.g. `ConditionalOnlyTransitionsResolvingShould`. The owner's permission is required before adding one.
8. **External services** are replaced by in-process fakes: WireMock for HTTP (arrives with the connectors), and a fake gRPC service for Google reCAPTCHA, whose SDK has no HTTP transport.
9. **No tests that only check configuration or migrations.** They run implicitly when the application boots.

## Conventions

- Test classes end with `Should`; test names are backticked behavior sentences.
- `// Given`, `// When`, `// Then` markers are the only comments in tests.
- Assertions use AssertJ.
