# Open Questions — decision queue

**Policy:** Do not resolve by assumption. Work through questions one at a time with a recorded decision and rationale.

1. **RESOLVED — Scope of `COMPLETED`:** The engine owns the end-to-end journey, including configured account/card provisioning, not just data collection.
2. **Pre-auth admission:** For OTP-first or service-selection-first signup, what is the minimum state created before proving the request is legitimate? What protection can reject scripted abuse before expensive state/provider calls?
3. **Logical ownership:** Does the JSON interpreter drive *all* steps (current direction) with Temporal optional only for specialized async execution, or is a durable orchestrator part of the core?
4. **Step definitions:** RESOLVED: a step is a business-defined unit, with one or many fields, optional action, sync/async execution and forward-only branches; `WAITING` is a state, not a step kind. OPEN: full JSON grammar; conditional `next` is AGREED as plain step ID or CEL `if`/`then`/`else` targeting forward steps. DECIDED: phone entry and phone verification are two business steps; mobile submits the OTP code to onboarding API, which invokes configured REST verifier; earlier client JWT approach superseded.
5. **Flow evolution:** DECIDED 2026-11-28: an onboarding stays on the flow it started with (task M012, done). OPEN: migrating onboardings in progress.
6. **OTP integration details:** RESOLVED: challenge providers own codes, resends and attempt counts (see the [provider contract](challenge-provider-contract.md)). OPEN: settings, response mapping and authentication of the generic `REST` provider (M007). **Async lifecycle:** RESOLVED at conceptual level: start a customer-owned REST connector, store a polling ID, backend polls and completes the waiting step. OPEN: authentication, retries, timeout, pending-response contract, and handling late poll responses.
7. **Customer edits (RESOLVED):** App Back navigation may revisit completed steps even though configured flow edges are forward-only. Resubmitting creates a new attempt, invalidates all subsequent steps/results, and re-resolves forward. **OPEN:** Define a configurable point-of-no-return boundary preventing edits before irreversible side effects (e.g., account provisioning); exact representation and handling are pending.
8. **Integration scope:** All core external actions use REST, including customer-owned bridges to Kafka/other brokers. OPEN: allowlisting/SSRF controls, connector auth and deployment.
9. **Security and governance:** Session token/binding design, rate limits, consent, PII retention, audit trail, tenant isolation and regulatory requirements.
10. **Operating envelope:** Throughput, retention, multi-tenancy, deployment model, observability and API SLOs.

## How to record a decision

- Date, question, decision, alternatives, rationale, implications.
- Update `spec.md` first, then `plan.md`, contracts, tests, and tasks.

## Security policy configuration

- RESOLVED 2026-11-29: Google reCAPTCHA Enterprise is the first CAPTCHA provider, behind a replaceable provider interface.
- OPEN: must every OTP send, including resends and resubmissions, need a fresh CAPTCHA? The earlier policy required it. With challenges inside steps, a CAPTCHA on the first step or on an earlier step is passed once, and a step offers its challenge options as alternatives.
- OPEN: budget, destination and global rate-limit thresholds, using actual traffic and provider pricing.
- OPEN: counter store and consistency model under distributed concurrent requests.
- OPEN: safe customer recovery when throttled without allowing attackers to force long phone lockouts.

11. **RESOLVED — Public terminal contract (revised 2026-11-19):** the ending is a terminal step, `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`, returned as HTTP 200 as the `step`, with `action.type = NONE` and a generic `payload` (the `nextStep` field was replaced on 2026-12-06, see ADR-056).

## API contract — agreed versus unresolved (2026-11-15)

**Resolved:** `session.jwt` refreshed on successful calls; `stepId` and `userInput` object (the free-form `additionalAttributes` was dropped on 2026-12-02); full step JSON Schema in `action.schema` (it was `nextStep.schema` until 2026-12-06, see ADR-056); `WAIT` and optional polling interval; `COMPLETE_ONBOARDING`; independent error response; internal integration mappings; no duplicated expiry/status fields.

**Resolved since:** endpoint paths and error codes are in the [OpenAPI contract](../src/main/resources/META-INF/openapi.yaml) and the README.

**Still open:** expiration bounds and concurrent refresh behavior; full async envelopes; JSON Schema dialect; duplicate step submission/idempotency (explicitly deferred; repeated challenge confirmation is decided in the [challenge design](challenge-design.md)). See `specs/002-flow-engine-mvp/contracts/README.md`.

## Async correlation — decision update (2026-11-15)

**Resolved:** The trusted session JWT supplies `onboardingId`; the engine uses it as DB lookup/correlation key and propagates `X-Onboarding-ID` as a header on all outbound REST calls (including async connectors).

**Revised:** Async uses a customer-owned REST connector and a saved polling ID. OPEN: pending-poll HTTP contract (is `202` necessary?), connector authentication, backend poll schedule, timeout, retries, stale results and safe restart. Outbox merely an optional example; Kafka envelope is outside the engine.

## Session lifetime (decided / open)

**Decided:** Configurable onboarding expiration (suggested initial default 1 hour); completed steps extend expiry by a configurable duration; expired session-scoped data is deleted. Resume requires a valid, unexpired session JWT and an existing onboarding (revised 2026-11-28).

**Open implementation details:** Cleanup scheduling, JWT/session expiry synchronization, whether polling during WAIT extends the session, and separately mandated legal/audit retention.

## Multiple flow types
**Agreed:** Concurrent flow definitions, each with a business `type`; the client app supplies `type` in the start request, and a new onboarding uses the highest valid version of that type. The engine is industry-agnostic, not bank-specific. **Open:** Server-side authorization of the requested type.

## Async REST connector — pending response (OPEN, 2026-11-15)

The start endpoint returns a polling ID. Subsequent polls must distinguish pending from completed success (`200`) and final failures. **Whether HTTP `202 Accepted` represents pending is explicitly undecided.** Do not codify it as mandatory until we agree.


## Flow JSON baseline — decisions (2026-11-16)

**Resolved:** The first step of a flow is the only step with no incoming transition; the onboarding is created when it succeeds (ADR-055). Step history uses integer `submission_version`.

## Resolved — challenges and flow progression (revised 2026-11-29)

- One flow resolver is responsible for the next step, from JSON configuration and persisted step history.
- Challenges exist only inside a step, with separate initiate and confirm calls; there is no CAPTCHA or OTP step type. See the [challenge design](challenge-design.md).
- Transitions are a separate flow-level `transitions` collection.
- No hidden injection of steps by another progression controller. Independent rate and spend controls are retained.

## Architecture review closure — 2026-11-16

**Resolved:** Separate flow-level transitions, invocation of optional integrations upon step execution, and a canonical illustrative `examples/flow.json`. **Deferred to implementation:** exact REST response mappings, pending async poll HTTP signal (including 202), connector error wire format and transport-level reliability/duplicate handling. These do not block technical planning.

## To revisit — known limits accepted for now (2026-11-30)

| Limit | Effect |
|---|---|
| Identical calls at the same instant are not idempotent | Stored data stays correct, but one call may get 400, 404 or 409, or 500 when the first step is confirmed twice; repeating it returns 200 |
| An earlier step is resubmitted while the last step's confirm waits for the provider | The onboarding completes, yet next step may show an earlier step, whose submit answers 409 |
| The same step is resubmitted while its confirm waits for the provider | The older input completes the step; the newer one stays pending |
| `DEBUG` logging is on by default and the REST layer logs everything | Logs hold session tokens and personal data |
| Local and test Postgres is older than the jOOQ dialect supports | A warning at runtime |
| A wrong `challengeId` before the first step succeeds | 404 `ONBOARDING_NOT_FOUND` instead of `CHALLENGE_NOT_FOUND` |
| Integrations support only `sync-rest` | `async-rest`, entered values and the `REST` challenge provider come later (M007) |
| The REST client brings no metrics | No `http_client_*` metrics for integrations |
