# Testing strategy

**Status:** Agreed 2026-11-19. Binding for every feature and task.

## Rules

1. **Integration first.** Test through the public API (REST Assured) against the real application and a real PostgreSQL (Testcontainers). Every behavior has at least its success path and its failure paths tested this way.
2. **Test data is JSON files.** Flows and other documents live as readable, pretty-printed files under `src/test/resources` (e.g. `flows/`, `flows/invalid/`) and are loaded by file name. No JSON assembled in code or built with string templates.
3. **Each test arranges its own data.** It inserts the data it needs into the database, runs, asserts, and removes the data in `@AfterEach`. Liquibase changelogs contain schema only; no test changelog and no seed data.
4. **Edge cases of the system stay integration.** Cases such as an expired session JWT or a replayed step history are set up in the test (an already expired token, extra SQL). Pure logic with many variations goes to a unit test (rule 7).
5. **Variations are parameterized.** One `@ParameterizedTest` over fixture files or inputs, not one near-identical test per case.
6. **No overlap, across both levels.** Before adding a test, check that no existing test already gives the same assurance. A unit test adds combinations the API tests do not have; it never repeats what an API test asserts, and an API test does not repeat every combination a unit test covers.
7. **Unit tests for business logic that stands alone.** Logic with no I/O and many variations is tested in unit tests: for example, mapping an integration's answer into a payload (nested objects, arrays, filters, defaults, optional values, templates, status classes), rendering placeholders, and the flow's own rules (history, transitions, graph checks). The API tests keep one success and one failure of the behavior; the unit tests hold the combinations, so there can be a hundred of them beside ten API tests. Each lives in its own small class, named after the use case, e.g. `ResponseMapperShould`.
8. **External services** are replaced by in-process fakes: WireMock for HTTP, and a fake gRPC service for Google reCAPTCHA, whose SDK has no HTTP transport.
9. **No tests that only check configuration or migrations.** They run implicitly when the application boots.

## Conventions

- Test classes end with `Should`; test names are backticked behavior sentences.
- `// Given`, `// When`, `// Then` markers are the only comments in tests.
- Assertions use AssertJ.
