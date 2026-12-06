# Research / Architecture Decision Log

**Status:** Work in progress. Entries reflect design discussion, not externally validated benchmarks.

| ID | Topic | Current position | Status |
|---|---|---|---|
| ADR-001 | Flow definition | JSON, versioned, company-configurable | Agreed direction |
| ADR-002 | Flow control | One logical owner of step graph and next-step progression | Agreed direction |
| ADR-003 | Category ordering | IDV, customer data, checks and provisioning may interleave | Agreed |
| ADR-004 | Step contract | Each step has input, output and optional action | Agreed direction |
| ADR-005 | Sync execution | REST invocation, process response and advance | Agreed direction |
| ADR-006 | Async execution | REST connector returns polling ID; engine persists WAITING and polls connector | Revised/agreed 2026-11-15 |
| ADR-007 | Persistence | Session state durable; app nodes can be stateless | Agreed direction |
| ADR-008 | Temporal | Not inherently required; premature idle workflow creation is a concern under attack | Open technology choice |
| ADR-009 | Reliability | Reliable REST connector start/poll, durable state and error handling needed; outbox remains merely an example | Design pending |
| ADR-010 | Security | Gateway, admission, rate limits, bot measures, OTP quotas | Proposed layered design |
| ADR-012 | CAPTCHA provider | Google reCAPTCHA Enterprise as the initial provider (replaces Cloudflare Turnstile), behind a pluggable provider interface; in-house providers are compiled in and read their settings from application config; server validation before each OTP send | Revised 2026-11-29 |
| ADR-011 | Lifecycle completion | Engine orchestrates end-to-end onboarding, including configured provisioning | Agreed 2026-11-15 |

| ADR-013 | Business step granularity | Step = business-designed screen/activity; one or many fields | Agreed 2026-11-15 |
| ADR-014 | Flow graph v1 | Forward-only with conditional branching; no loops or subflows | Agreed 2026-11-15 |
| ADR-015 | Execution status | WAITING is a runtime state, not a separate step type | Agreed 2026-11-15 |

| ADR-016 | Phone proof step | Separate collect-phone then verify-phone business steps; OTP send/validate through engine-configured integrations; mobile communicates only with onboarding API; earlier JWT-only design superseded | Revised 2026-11-15 |

## Risks to investigate

- Adversaries creating huge numbers of anonymous sessions and idle workflows.
- Fake OTP starts and verification brute force causing direct costs.
- Connector response forgery, stale polling results, and cross-session correlation leaks.
- JSON configuration accidentally allowing SSRF or arbitrary internal network calls.
- Flow version changes while sessions are in flight.
- Complex conditional loops or invalidation cycles.
- Deleting expired sessions while provisioning side effects remain outstanding.

## External methodological reference

- GitHub Spec Kit: https://github.com/github/spec-kit ; its project-wide constitution and per-feature spec/plan/tasks conventions inform document placement only. This is not a vendor design endorsement.

| ADR-017 | Storage/REST/async steps | Storage-only and integration-backed business steps; action configuration specifies transport, mapped inputs, headers and outputs | Agreed 2026-11-15 |
| ADR-018 | REST response policies | Explicit provider business error mapping; invalid code may retry same step; bounded technical retries; no blind header/payload forwarding | Agreed 2026-11-15 |
| ADR-019 | Completion representation | Terminal successful/unsuccessful outcomes required; special END step versus terminal edge unresolved | Open 2026-11-15 |
| ADR-020 | On-submit action | Configured side effect can run after form submit, e.g., OTP send after phone collection; enforce admission controls | Agreed direction 2026-11-15 |

## Agreed API contract decisions (2026-11-15)

| ID | Decision | Status |
|---|---|---|
| ADR-021 | Step request includes `stepId`, `session`, `userInput` object and `additionalAttributes` | Agreed |
| ADR-022 | Step response includes refreshed `session.jwt`, `nextStep`, `additionalAttributes`; no separate `status` or duplicated JWT `expiresAt` | Agreed; response shape superseded by ADR-056 |
| ADR-023 | Form `nextStep` returns full JSON Schema, not a list of fields; `userInput` validated server-side | Agreed; response shape superseded by ADR-056 |
| ADR-024 | `WAIT` is a `nextStep` instruction with optional poll interval | Agreed; response shape superseded by ADR-056 |
| ADR-025 | `COMPLETE_ONBOARDING` is a success instruction; terminal rejection is a separate HTTP error payload with no `nextStep` | Superseded 2026-11-19 by the decision below |
| ADR-026 | Client and server may exchange dynamic `additionalAttributes`; integrations must use explicit mappings and trust boundaries | Agreed |
| ADR-027 | `session.jwt` refreshed on each successful request, subject to absolute expiry / concurrent refresh safeguards | Agreed direction |
| ADR-028 | No additional public step execution ID or idempotency-key requirement for now | Deferred deliberately |

**Supersedes:** ADR-019's unresolved terminal representation (resolved 2026-11-19 below). Previous contract placeholder responses with top-level `state` / `sessionId` are superseded.

## Decision — CEL forward branching (2026-11-15)

**Agreed:** Keep `next` as either a literal step ID or a simple `if`/`then`/`else` expression evaluated with CEL against current step results. For example, `result.score >= 70` selects `premium-account`, otherwise `standard-account`. Flow definitions are validated and CEL expressions compiled on loading. v1 remains forward-only (no loops/backward edges). Execution failures and retry policies are handled separately from business branching. A specific CEL library/engine language is not selected yet.

## Decision — Async correlation and dispatch (2026-11-15)

| ID | Decision | Status |
|---|---|---|
| ADR-030 | Use the `onboardingId` from the validated session JWT as the onboarding database lookup key and common integration correlation ID | Agreed |
| ADR-031 | Propagate `X-Onboarding-ID` on outbound REST requests and equivalent header/metadata on async messages | Agreed |
| ADR-032 | Async results update the waiting step; subsequent app polling resolves the next step via the flow | Agreed |
| ADR-033 | Transactional outbox is **an example option**, not a committed implementation; reliable dispatch strategy TBD | Open |

Security caveat: correlation is not authorization. Authenticate incoming provider results and distinguish pending steps/actions when needed.

## Decision — Session lifetime and recovery (2026-11-15)

| ID | Decision | Status |
|---|---|---|
| ADR-034 | Session expiration is configurable; **1 hour** is the proposed default | Agreed (default provisional) |
| ADR-035 | Each completed step extends session expiration by a configurable duration | Agreed |
| ADR-036 | Expiration deletes all session-scoped onboarding data, including attempts; any legally required audit retention is a separate policy | Agreed principle |
| ADR-037 | Resume validates session JWT, extracts `onboardingId`, checks an existing unexpired DB session and resolves the next step; missing/expired sessions cannot resume | Agreed |

Open: cleanup mechanism, coordination of token renewal with database expiry, and behavior on idle polling / WAIT without a completed step.

## Decision — Back navigation, downstream invalidation, irreversible boundaries (2026-11-15)

**Agreed:** Flow edges remain forward-only. The app may navigate back to edit an earlier completed step; resubmission becomes a new numbered attempt, and all subsequent steps/results are invalidated. The latest valid attempt is authoritative. **Design later:** A configurable point of no return must prohibit navigating back past irreversible operations such as opening a bank account. Exact shape/behavior is unresolved.

## Decision: multiple concurrent flow types
Agreed: Support multiple onboarding flows concurrently across industries. Each flow definition has a business `type` (e.g., RETAIL_SIGNUP, PERSONAL_BANKING), separate from its ID and version. The client app sends the requested `type` when starting onboarding. Validating/authorizing that type and resolving multiple versions remain open for detailed design.

## Decision — Async through REST connectors (2026-11-15)

- **Agreed:** The engine does not implement Kafka/RabbitMQ clients. A customer-provided REST connector integrates with its own asynchronous infrastructure.
- Start the job with REST; store the returned polling ID and mark the step waiting. Backend polls the connector; mobile polling remains a separate mechanism. Final HTTP 200 is success; configured errors are failures (technical retries remain policy-driven).
- **Open question:** Is HTTP `202 Accepted` required for still-processing, or can another explicitly configured response represent pending?
- Transactional outbox is not an adopted design decision.


### 2026-11-16 — Flow entry, attempt naming, OTP gates

**Agreed (revised 2026-11-18):** No `startStep`; the entry step is the single step with no incoming transition. The integer per-step attempt counter is named `submission_version` (not a schema version). CAPTCHA verified server-side before SMS **and email verification/OTP** dispatch; this includes the first send.

### ADR-045 — Single resolver and explicit CAPTCHA steps (agreed 2026-11-16)

> The step types here are superseded by ADR-052 (2026-11-29).

The JSON flow and the database's step-completion history are the source of truth for all step progression. The resolver validates the path through the last completed step and determines the next configured step (or `WAIT`). CAPTCHA is a regular, explicitly declared step: successful provider verification completes that step. Two required CAPTCHA challenges mean two distinct steps. No secondary policy engine inserts or determines `nextStep`. Independent rate limits, quotas and spending controls remain necessary.

**Not yet decided:** Flow-level `transitions` vs step-level `next` representation.

### Decision (2026-11-16): optional step integrations
Steps have an explicit input schema, while the `integration` object is optional and omitted for steps requiring no external call. If configured it uses `type` (`sync-rest`/`async-rest`), `mapping`, and `connectivity` (URL, path, method, headers, payload).


### 2026-11-16 — OTP initiation and confirmation classification (agreed)

> The step types here are superseded by ADR-052 (2026-11-29).

`initiate-otp` is a mobile-facing `CHALLENGE` step with an OTP-delivery REST integration; `confirm-otp` is a `USER_INPUT` step with a code schema and an OTP-verification REST integration. The next business step after successful phone confirmation is address collection; risk assessment follows address. They are separate steps with transitions at flow level. The previous example using an app-facing `INTERNAL` send-SMS step and `CHALLENGE` confirmation is superseded. Integration remains optional for any step.

### 2026-11-16 — Resolving a WAIT into a terminal ending (agreed)

Superseded by the 2026-11-19 decision: the ending is a terminal step. After a risk step waits asynchronously, mobile polling uses the ordinary next-step endpoint and receives the terminal step the resolver selects, as HTTP 200.

### Decision — terminal steps (2026-11-19)

| ID | Decision | Status |
|---|---|---|
| ADR-046 | The end of an onboarding is a **terminal step** defined in the flow: type `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`. A transition leads to it like to any step. | Agreed |
| ADR-047 | A terminal step has no outgoing transitions; every other step must have at least one. The validator enforces both. | Agreed |
| ADR-048 | Both terminal steps are returned as HTTP 200 `nextStep` with `id`, `type` and a generic flow-defined `payload` (what the app should call next, a new token, an explanation for the user). The engine does not interpret the payload. | Agreed; response shape superseded by ADR-056 |
| ADR-049 | Business rejection is no longer a separate HTTP error payload; it is a `REJECT_ONBOARDING` step. Technical failures and invalid sessions remain error responses. | Agreed, reverses ADR-025 |
| ADR-050 | Testing approach: integration tests through the API first, JSON fixtures, per-test data setup and cleanup, unit tests only as approved exceptions. See [testing-strategy.md](testing-strategy.md) | Agreed 2026-11-19 |

### Decision — canonical sequential example and readiness (2026-11-16)

> The CAPTCHA and OTP steps here are superseded by ADR-052 (2026-11-29).

- Maintain `examples/flow.json` as the baseline example: phone → CAPTCHA → initiate OTP → confirm OTP → address → async REST risk → complete/reject.
- `steps` describe execution; separate `transitions` define the next step and CEL branching.
- Invoking a step invokes its optional configured integration; no `onEnter`/`onSubmit` configuration. `INTERNAL` steps are executed server-side and not returned as a mobile `nextStep`.
- OTP initiation is a client-facing `CHALLENGE` triggering its REST send action; confirmation is `USER_INPUT` triggering its REST verify action.
- Remaining specifics (connector response-mapping DSL, async pending HTTP status, exact error contracts) are explicitly deferred to detailed design/implementation. Conceptual architecture considered complete.

### Decision — Kotlin + Quarkus (2026-11-16)

Use Kotlin as the implementation language and Quarkus as the application framework. Other infrastructure choices remain open.

### Decision — YAML application configuration (2026-11-17)

Application configuration uses YAML (`src/main/resources/application.yml`, via `quarkus-config-yaml`) instead of `application.properties`. Environment differences use Quarkus profile sections and environment-variable placeholders; secrets are never committed. Java 25 (LTS) is the build/runtime target (verified with Quarkus 3.40.1, Kotlin 2.4.21).

### Decision — Group ID and main package (2026-11-17)

Gradle group ID is `io.altera`; the main Kotlin package is `onboarding.bff`, with internal packages (`api`, `flow`, `steps`, `integrations`, `persistence`, `security`, `config`) beneath it.

### Decision — Port and configuration style (2026-11-17)

The service does not use Quarkus default port 8080: HTTP `8100`, overridable via `HTTP_PORT`. Test port is `18100`. A management port is intentionally not configured for now. Configuration follows the Plumery services' conventions (`application.yml`, `${ENV_VAR:default}` for environment-specific values, devservices disabled, graceful shutdown).

### Decision — flows loaded on demand (2026-11-27)

The active flow of a type is read from the database, validated and cached on its first request, replacing loading at startup. A new flow type becomes available without a restart; changing an already cached flow still needs one. An invalid flow no longer stops startup: requests for its type fail.

### Decision — blocking code on virtual threads (2026-11-28)

Endpoints are plain blocking Kotlin running on virtual threads (`@RunOnVirtualThread`); coroutines are not used. Design target per instance: 100 requests per second with 200 waiting at once. A step may later run several external calls in parallel on separate virtual threads, with a plain executor (structured concurrency is still a preview in Java 25). Rules: no database connection or transaction is held during an external call; every external call has a timeout, with a default that a flow step can override. Fallback if virtual threads cause problems: worker threads (`@Blocking`).

### Decision — package layout (2026-11-28)

Under `onboarding.bff`: logic lives in `core` (`onboarding`, `flow`, `steps`, `exceptions`); technical parts sit outside it (`api`, `persistence`, `security`, later `integrations`). No ports and adapters for now: `core` uses the repositories directly. Replaces the 2026-11-17 package list.

### Decision — session expiry and missing sessions (2026-11-28)

Expiry is enforced by the session JWT only: an invalid or expired JWT answers 401 `INVALID_SESSION`. The database lookup no longer filters on `expires_at`, which stays for cleanup; a missing session row answers 404 `SESSION_NOT_FOUND`. Ending a session early means deleting its row. Revises ADR-037.

### Decision — onboarding and session vocabulary (2026-11-28)

**Onboarding** means the journey and its database row (table `onboardings`, `OnboardingRepository`). **Session** means only the JWT giving the app access to it (`session.jwt`, 401 `INVALID_SESSION`). A missing onboarding answers 404 `ONBOARDING_NOT_FOUND`, replacing `SESSION_NOT_FOUND`.

### Decision — a flow validates itself (2026-11-28)

A `Flow` object cannot exist with an invalid graph: it checks its rules on creation. `FlowParser` first checks the document shape against `flow.schema.json`.

### Decision — formatting (2026-11-28)

Kotlin is formatted with Spotless and ktlint, 120 characters per line. Local builds and a pre-commit hook apply it; CI only checks.

### Decision — flow versions (2026-11-28)

An onboarding stores the flow `type` and `version` and keeps using them. The database allows one flow row per type and version; there is no `active` flag. A new onboarding uses the highest version that is valid when loaded, an invalid one being skipped with an error log. That choice is cached for 10 minutes (configurable). Problems that only appear after loading are fixed with downtime. A change to a flow is a new version. Existing onboardings were removed by the migration. Revises "flows loaded on demand" (2026-11-27).

### Decision — local configuration (2026-11-28)

The default HTTP port is `8099`. `.env` holds only settings without a default (`DB_PASSWORD`, `SESSION_JWT_SECRET`, and since 2026-12-02 `SESSION_LIFETIME` and `SESSION_START_LIFETIME`); every other setting has its default in `application.yml` and can still be overridden by an environment variable. Revises the port in "Port and configuration style" (2026-11-17).

### Decision — START step and two-phase challenges (2026-11-29)

Agreed. The flow format and a first challenge slice on input steps are implemented; the rest is not yet. Details in the [challenge design](challenge-design.md).

| ID | Decision | Status |
|---|---|---|
| ADR-051 | Every flow has one `START` step, which comes first. Nothing is saved until it completes; its state travels in an encrypted session. | Agreed |
| ADR-052 | Challenges exist only inside a step, with a list of options and separate initiate and confirm calls. The `CHALLENGE` step type is removed, which replaces the separate OTP initiation and confirmation steps. | Agreed |
| ADR-053 | The engine creates the `challengeId` and owns the session and database. Providers keep their own state, and own attempts, expiry and the destination check. | Agreed |
| ADR-054 | A step stays `PENDING` until its challenge is done. Failed attempts are not stored by the engine. | Agreed |

### Decision — debug logging (2026-11-29)

Every API call puts the `onboardingId` into the MDC as its first action, so the API layer generates it on start and reads it from the verified session otherwise. Key methods log input and result at `DEBUG`, inside the method doing the work. The REST layer logs requests and responses in full, including session JWTs and user input, which goes against the requirement of no PII in operational logs by default. Below it, user input is logged as field names only, and credentials are never logged. Exceptions are logged by their mapper only; one that hides its reason carries the original exception as cause.

### Decision — ended onboardings never change (2026-11-30)

Once an onboarding is `COMPLETED` or `REJECTED`, no step and no challenge can change it, including through a request that was already in progress. Every save updates the onboarding only while it is `IN_PROGRESS` and is rolled back otherwise.

### Decision — encrypted session and CAPTCHA on START (2026-11-30)

The session is a JWE (direct encryption, AES-256-GCM) with a key derived from `SESSION_JWT_SECRET` by SHA-256, replacing the signed JWT. With a challenge on `START`, the session holds the flow and `challengeId` for 10 minutes (`SESSION_START_LIFETIME`) and nothing is saved until it passes. A repeated confirm answers with the current step without checking the proof, replacing the saved proof hash planned before. Simultaneous successful confirms are not handled. Prolonging the session when a step completes remains separate (M010).

### Decision — passed challenges are idempotent (2026-11-30)

Calls are idempotent where a repeat can be recognised. Initiate and confirm of a passed challenge answer 200 with the current step, also on an ended onboarding, without calling the provider or writing. This replaces refusing a repeated initiate of `START` and answering 409 or 404 for other passed challenges. Replaced challenges stay 404, and submits are unchanged.

### Decision — drop additionalAttributes (2026-12-02)

The free-form `additionalAttributes` is removed from every request and response, which supersedes ADR-021, ADR-022 and ADR-026. A flexible `schema` per step covers input, the step's `payload` covers output, and IP address and user agent come from HTTP headers. If `START` needs data before any step exists, it gets a `schema`, to be designed when a real use case appears.

### Decision — the onboarding is created when its first step succeeds (2026-12-02)

ADR-055 supersedes ADR-051 and the `START` part of ADR-052. There is no `START` step type: the first step is the step with no incoming transition, and the orchestration alone decides that the onboarding is created when it succeeds, so users only configure steps. Start returns the first step and an encrypted session (flow, version, onboarding id) and writes nothing. A submit with a challenge keeps the validated input (at most 4 KB) and the `challengeId` in the session; without one it creates the onboarding and its first row at once. Next step before then is answered from the session. Once the onboarding exists the first step is an ordinary, resubmittable step. A `USER_INPUT` step needs a `schema` or a `challenge`. `USER_INPUT` keeps its name.

### Decision — integrations and the terminal payload (2026-12-02)

A step can have a `sync-rest` integration, first used on a terminal step. The engine calls it whenever it returns that step, sends `Idempotency-Key` (`<onboardingId>:<stepId>`) and `X-Onboarding-ID`, and copies mapped fields of the answer into the step's `payload`, so the app never sees a third party's format. The documented terminal `payload` fields are `message`, `call` and `accessCode`. Values in the flow are `${onboardingId}`, `${flowType}`, `${flowVersion}` and `${env.NAME}`; other names refuse the flow. Timeouts and 5xx answers are retried as many times as the integration's `retries` says. Failures answer 500 `INTEGRATION_UNAVAILABLE`, and we never answer 502, 503 or 504. The call uses the Quarkus REST client through the JAX-RS client API; it brought no automatic client metrics.

### Decision — explicit configuration, no risky defaults (2026-12-02)

Where a default could make the system behave wrongly, the operator must say what they want. In flows: an integration's `connectivity.method`, `retries` and `timeoutSeconds` and its `dataContract.response` mapping, and a challenge's `passThroughOnTechnicalError`, are required. In configuration: `SESSION_LIFETIME` and `SESSION_START_LIFETIME` have no default, and the application defaults for integration retries and timeout are removed. A missing value refuses the flow when it loads, or stops the service at startup. Left as they are: values where absence plainly means none (`headers`, `payload`) and infrastructure settings such as ports and the database host.

### Decision — an integration's data contract (2026-12-02)

An integration separates how it is called from what it exchanges: `connectivity` holds `url`, `method`, `retries` and `timeoutSeconds`, and `dataContract` holds the `request` (`headers`, `payload`) and the `response` mapping. This replaces the earlier layout with `headers` and `payload` inside `connectivity` and `response` beside it.

### Decision — response rules per status (2026-12-03)

`dataContract.response` is a list of rules, each with the statuses it covers (codes or classes) and a `map`. Values come from the body (Jayway JSONPath, compiled at load), a header, the status, the raw text or a template mixing them, and may be `optional` or have a `default`. A status no rule covers is an error; a covered status is never retried. This replaces the single `$.field` mapping, which handled only flat JSON answers of a 2xx call.

### Decision — one HTTP client per host (2026-12-03)

Integration calls use one client per host and timeout, each with its own connection pool of `INTEGRATION_HTTP_POOL_SIZE` connections (required, no default), so a slow third party cannot exhaust another's connections. Calls per pod, not across pods.

### Decision — integrations on any step but the first (2026-12-03)

An integration runs whenever its step is returned, whatever the step type, and the mapped values reach the app in the step's `payload`, now also on input and challenge steps. The first step cannot have one (no onboarding exists yet), and a flow that gives it one is refused at load.

### Decision — backend work is its own `INTERNAL` step (2026-12-03)

The `INTERNAL` step type stays. Backend work, such as a risk check, is a step the user never sees, not behaviour attached to the previous step. The previous step then stays simple: it completes when its input and challenge pass, whatever the backend does. The `INTERNAL` step has its own row, idempotency key, retries and place in the history, so resubmitting an earlier step reuses the history rule we have, and `WAIT` is the answer while its row is pending. Attaching the work to the previous step was rejected because that step would need a third pending state, a list of actions for several calls in a row, and a new rule for dropping the stored result on resubmit. Nothing runs `INTERNAL` yet (M026).

### Decision — retries, bulkhead and circuit breaker from Fault Tolerance (2026-12-04)

Integration calls use SmallRye Fault Tolerance built in code, not a hand-written retry loop and not annotations, because the retry count comes from each flow. A guard per host adds a bulkhead and a circuit breaker; a retry guard per retry count adds a pause between attempts. Refused calls answer 500 `INTEGRATION_UNAVAILABLE`, like every other integration failure. The five settings (`INTEGRATION_BULKHEAD_LIMIT`, `INTEGRATION_RETRY_DELAY`, `INTEGRATION_BREAKER_REQUEST_VOLUME`, `INTEGRATION_BREAKER_FAILURE_RATIO`, `INTEGRATION_BREAKER_OPEN_DURATION`) are required and have no default.

### Decision — unsupported flow configuration refuses the flow at load (2026-12-04)

A flow that asks for something the engine cannot run yet is refused when it loads, not answered with 501 for each user. The first case is a step with more than one challenge option; it is now a flow check, and the runtime `ChallengeNotSupportedException` is removed. The same rule applies to an `async-rest` integration and a step type nobody runs (`INTERNAL`), which still answer 501 at runtime until their checks are added (M025).

### Decision — internal steps, if/then/else conditions and FAILED (2026-12-05)

An `INTERNAL` step is a normal step that the engine runs instead of the app: right after the previous step completes, and again on resume. It has its own row and result, and the integration code is the same as for any step. Branching is one transition, `{ "from", "if", "then", "else" }`, with a CEL condition over `stored.<stepId>.<field>` (user input of completed steps) and `result.<field>` (the result of the step being left); conditions are compiled and type-checked when the flow loads, and each step has at most one outgoing transition. CEL-Java is pinned to 0.13.1 because newer versions need a newer protobuf than the Quarkus platform. A permanent failure (an unmapped 4xx, a required value missing, or a condition that cannot be evaluated) ends the onboarding as `FAILED` and answers 409 `ONBOARDING_FAILED`; temporary failures (timeouts, 5xx) change nothing and are retried on resume. An `async-rest` integration is refused when the flow loads, replacing the runtime 501. Async `INTERNAL` steps with `WAIT` (M027) and renaming `next-step` to `resume` (M028) come later.

### Decision — what a condition can read (2026-12-05)

A condition reads `stored.<stepId>.input` and `stored.<stepId>.result` for every completed step, and `result` (the mapped result of the step being left). A condition that reads anything else, such as the raw answer, is refused when the flow loads. The request an integration sent is not exposed, since no routing decision needs it. The onboarding's own fields are not exposed yet; they come with `StartedOnboarding` (M024).

### Decision — the first step may have an integration (2026-12-05)

The first step is a normal step: it may have an integration, which runs every time the step is returned (at start, on resume, and when its challenge is initiated). This supersedes the rule that refused it. Start is open before any CAPTCHA, so a flow that wants protection puts a CAPTCHA-only step first and the integration on the second step; a flow that puts an integration on the first step accepts that every start calls the third party.

### Decision — tampering protection for what a step sent (2026-12-05)

A step may declare `tamperingProtection: { target, store }`, naming two payload fields. When the step is sent to the app, the engine keeps a signature (a SHA-256 hash) of those two values, with the step id, in the encrypted session. When the app submits, the engine signatures the same two fields of the request and compares; a mismatch answers 403 `INPUT_TAMPERED` and saves nothing. On success only the `store` value (such as the terms version) is saved, in the step's `result`, not the shown text. The integration is not called again at submit. The session is built in one place, so every response carries the signature of the step it shows, and the app must send the latest session. The check runs after the input schema (400) and before the transition decides what an unticked box means.

### Decision — protected fields and ignored fields are separate settings (2026-12-05)

`tamperingProtection` now lists the fields to sign (`fields`), and a separate `storeConfig.ignoredFields` lists fields that are not saved. This replaces `tamperingProtection: { target, store }` and the copy of a stored value into `result`: the saved input is simply the request minus the ignored fields, so the terms version stays in `input` and the long text is dropped. `storeConfig` works on any step, not only protected ones, and saving everything stays the default. A flow is refused at load when a protected field is not a required field of the step's schema, or an ignored field is not a property of it.

### Decision — protected fields are strings (2026-12-05)

Only string fields can be protected. Numbers can be written differently by different clients (`3` and `3.0`), objects can reorder their keys, and normalizing all of that adds code for no gain: a version is a string such as `"v3"`. A flow is refused at load when a protected field is not a required string field of the step's schema, and signing a payload value that is not a string fails.

### Decision — the REST challenge provider is configured in the flow (2026-12-05)

One `REST` provider is code; each challenge using it is configuration. A challenge option with provider `REST` carries an `initiate` and a `confirm` call in the integration format, run through the existing client with its retries, bulkhead and breaker. Request templates can use `${challengeId}`, `${input.<field>}` and, in `confirm`, `${proof.<field>}`; a response rule of a `confirm` call has an `outcome` (`PASSED`, `FAILED`, `ERROR`) that decides the result, and a rule of any other integration must not have one. The provider interface now receives a `ChallengeCall` (challenge id, option, saved input, onboarding context), so the saved input reaches every provider.

### Decision — integrations can send the data collected so far (2026-12-05)

A request of any step integration can use `${stored.<stepId>.input.<field>}` and `${stored.<stepId>.result.<field>}`, the same saved data conditions read, taken from the steps that still count on the user's path. Names are checked when the flow loads: the source step must exist and differ from the current step, an input field must be in that step's schema and not in its `storeConfig.ignoredFields`. A value missing at call time is a permanent failure. Placeholder names may contain hyphens; challenge calls of the `REST` provider do not read `stored` yet, only the saved input of their own step.

### Decision — raw integration answers are not saved (2026-12-06)

**Context.** `step_submissions` had three data columns: `input`, `result` and `response`. `response` held the raw answer (status, headers, body) of an `INTERNAL` step's integration, only when its flow set `dataContract.storeResponse`, so a condition could read `response`.

**Principle.** Store only the business state needed for orchestration, recovery and downstream decisions. Logs are for diagnostics, not the database.

**Decision.**

- `input` is the validated data the user submitted, needed by the flow.
- `result` is the business data the flow maps from an integration answer: an `INTERNAL` step's answer, or a challenge's confirmation when it passes.
- The raw answer is not saved. Status, headers and body are transport details, not business state.
- Routing and later steps use `result`. A value they need is mapped into `result` by the flow's response rules.
- `step_submissions.response`, `dataContract.storeResponse` and the `response` name in conditions are removed (migration `010`).

**Why.** Keeping both the mapped result and the raw answer stores the same data twice, in two shapes, and keeps third-party data the engine does not use. One representation is easier to read, test and secure.

**Trade-offs.**

- A flow author must map every value a decision needs. A forgotten field is found when the flow is written, not by reading a stored answer later.
- The raw answer is not available afterwards for audit or replay. Diagnosis relies on logs and metrics, which today record the call, the status and failures, not the body.
- Data already saved in `response` is dropped by the migration. Its rollback restores the column, not the data.
- A stored flow that still sets `storeResponse`, or a condition that reads `response`, is refused when it loads.

**Current behavior and intention.** The behavior above is implemented and covered by the tests. Keeping diagnostics out of the database is the intention behind it; no log or audit store for raw answers exists, and none is decided.

### Decision — a response has a stable step and an action (2026-12-06)

ADR-056 supersedes the response shape of ADR-022, ADR-023, ADR-024 and ADR-048 (`nextStep`). Requests, endpoints and error bodies are unchanged.

**Problem.** A normal input step was sent as `InputStep` with `nextStep.schema`. After the user submitted a challenged step, the same business step was sent as `ChallengeStep` with `next` and no schema. Both said `type = USER_INPUT`, so the app had to guess a form or a challenge from which fields were present. Sending the phone form's schema again during initiation would have been wrong too, because the next request no longer carries the phone.

**Decision.** Every successful response is `session`, `step` and `action`.

- `step` is the business step: `id`, `type` and an optional `payload`. It keeps its identity while a challenge runs.
- `action` says what the app does next in that step: `SUBMIT_INPUT`, `INITIATE_CHALLENGE`, `CONFIRM_CHALLENGE` or `NONE` (a terminal step). The app calls the endpoint that goes with it and does not send `action.type` back.
- The schema of the next app-supplied data is `action.schema`, never `step.schema`. It is the step's input schema for `SUBMIT_INPUT`, and the configured `confirmSchema` for `CONFIRM_CHALLENGE`. `INITIATE_CHALLENGE` has none. Nothing is inferred from the challenge type or from provider placeholders.
- `action.data` is provider output for the screen, not a schema.
- A challenged phone is one `phone` step. Passing the challenge returns the next step directly.
- A proof is checked against `confirmSchema` before the provider is called: a mismatch is 400 `INVALID_INPUT`, a well-formed proof the provider does not pass is 400 `CHALLENGE_FAILED`.
- The step definition's `schema` in the flow file still validates `userInput` on the server.

**Why.** A step says where the customer is. An action says which request to make next and what to put in it. Keeping them apart removes the guessing, and a challenge needs no extra business step.

**Rejected.**

- Modelling collect, initiate and confirm as three business steps: more steps and transitions for one screen of the customer's journey.
- Keeping `nextStep` and adding a discriminator: the shapes would still differ, and the old schema would still describe data already submitted.
- `initiateSchema`: initiate `data` is accepted but ignored by the engine, so validating it would promise something that is not used.

**Consequences.**

- The response change is breaking. Clients move from `nextStep` to `step` and `action`; both shapes are not sent side by side. The mapping is in the [API doc](api.md).
- A flow without `confirmSchema` keeps working and enforces no proof shape.
- Resume: `POST /next-step` returns a pending challenge as the same step with `INITIATE_CHALLENGE` and the same `challengeId`, from the `PENDING` row or, for the first step, from the session. It never calls a provider.
- **Known limit.** The engine saves neither that a challenge was initiated nor the provider's answer. After a lost initiate response it cannot rebuild `CONFIRM_CHALLENGE` and shows `INITIATE_CHALLENGE`, which does not say whether a message was sent. Fixing this needs a saved phase, and is not part of this change.
- No database change.

### Decision — a payload field can be sent only with the input action (2026-12-06)

ADR-057 refines ADR-056. A step's `payload` was sent with every action of the step, so a task meant to run once, such as `INITIALIZE_IDENTITY_SDK`, came back with `INITIATE_CHALLENGE` and `CONFIRM_CHALLENGE` too.

A step can have `inputPayload`, static fields added to `step.payload` only while the action is `SUBMIT_INPUT`. `payload` is unchanged and still comes with every action; if both define a field, `payload` wins. Only `USER_INPUT` steps may have `inputPayload`, and the flow is refused when it loads otherwise.

**Why a field and not a rule.** Dropping the whole payload during a challenge would also drop fields the app still needs, such as a brand or a text. The flow author says which fields are for the input action only.

A field of the step's `tamperingProtection` must not be only in `inputPayload`: the signature is made for every response of the step, and the field would be missing from the others. The flow is refused when it loads.

**Rejected.** Dropping `payload` from challenge responses; a payload per action type for every action: more configuration than one case needs.

**Consequences.** The response shape is unchanged, and flows without `inputPayload` behave as before. For a flow that uses it, `step.payload` depends on `action.type`. The task for the confirm phase is provider data (`action.data`), set as a constant in the initiate rule's `map`. Resume is unchanged: a pending challenge comes back as `INITIATE_CHALLENGE` with `payload` only.
