# Product-wide requirements — Configurable Onboarding Engine

This document preserves the complete initial product specification, including scope beyond the first MVP. Feature deliverables are defined separately under `specs/`.

# Feature Specification: Configurable Onboarding Engine

**Status:** Draft / discovery. **Original feature:** product-wide. **Created:** 2026-11-15.

## Purpose

Allow an adopting organization to define onboarding journeys in a static, versioned JSON flow document, without writing new orchestration logic for each journey. A client starts a journey, receives the next customer-facing instruction or waiting state, submits answers, and the engine performs configured synchronous/asynchronous steps until the chosen completion boundary is reached.

## User stories / acceptance scenarios

### US1 — Define a journey (P1)
As an integrator, I can define and deploy a validated flow whose ordered/conditional steps mix different kinds of work.

- Given a configured flow, when the API starts the flow, then the engine loads an immutable applicable version.
- Given any interleaving of customer questions, IDV, internal checks, and provisioning, when a result arrives, then the configured next transition is evaluated centrally.
- Given invalid schema, unknown action type, or missing transition, configuration is rejected before runtime.

### US2 — Submit data and resume (P1)
As a customer, I can answer the current step and resume safely.

- The engine accepts only input for an authorized and currently allowed step; schema violations return safe errors.
- Session state survives process restart; repeated next-step requests are consistent.
- Editing a previous answer invalidates dependent data/results according to a configured, deterministic policy (reconfirmation required).

### US3 — Synchronous action (P1)
As an integrator, I configure an action that performs a REST request and consumes its typed response.

- On success, step output is stored and the engine evaluates the next transition while the caller may remain waiting for the HTTP response.
- On business rejection, the result follows a configured business path rather than being treated as an infrastructure failure.
- Network failure and timeout follow an explicitly defined technical-error policy.

### US4 — Asynchronous action (P1)
As an integrator, I configure a customer-owned REST connector that starts background processing and can be polled for completion.

- After starting the REST connector operation and receiving its polling ID, the engine records a durable `WAITING` state.
- Repeated authorized mobile `next` queries while pending return `WAIT`; the backend polls the connector independently.
- Final HTTP `200` stores mapped step output (e.g. risk score) and resumes transitions; final connector errors follow configured policies.
- Unrelated or late poll results cannot advance the wrong session. The pending-result HTTP representation (possibly `202`) remains open.

### US5 — Abuse protection (P1)
As an operator, I can protect public pre-login endpoints against automated fake sessions, OTP/SMS bombing, brute force, and provider-cost amplification.

- Before an SMS or OTP delivery, the server enforces the configured anti-bot policy (such as a passed CAPTCHA challenge), independent of session or source IP novelty.
- Rate limits apply simultaneously to destination phone number, session, IP/network/device signals where available, and global/provider budgets. A fresh session or IP cannot reset destination or global limits.
- Failed verification guesses are counted separately from OTP sends, and codes are short-lived and single-use.
- Exceeded limits throttle or reject; avoid automatic long phone-number lockouts that attackers could deliberately trigger.
- The frontend is untrusted, and no costly provider call or durable workflow is initiated before mandatory admission checks pass.

### US6 — Visibility and integration (P2)
As an operator/integrator, I can observe step transitions and consume lifecycle/step events without exposing sensitive input.

## Requirements

### Confirmed from current design discussion

- **FR-001** Accept a declarative, versioned JSON flow definition identifying a journey and its steps.
- **FR-002** Each step has a defined input, output, and optional action.
- **FR-003** Steps may belong to customer input, IDV, internal/external verification, or post-decision provisioning; there is no mandatory category order.
- **FR-004** One logical flow controller manages step selection, ordering, branching, and progression.
- **FR-005** Support storage-only steps, synchronous REST actions and asynchronous actions **via customer-managed REST connectors**; execution behavior is declared per business step.
- **FR-006** A sync action can complete within an API request and allow the engine to advance.
- **FR-007** An async action starts a customer-owned REST connector job, stores its polling ID with durable `WAITING` state, exposes `WAIT` through the next-step endpoint, and resumes after backend polling sees final success/error or timeout.
- **FR-008** Persist onboarding state durably; do not require sticky application instances.
- **FR-009** Preserve selected, explicitly mapped action output for later transition logic (e.g., risk score); expose only allowlisted dynamic attributes to mobile.
- **FR-010** Distinguish business rejection from technical failure.
- **FR-011** Clients cannot choose arbitrary internal steps, skip server-validated progression, or invoke privileged adapters directly.
- **FR-020** A step is a **business-defined unit of the journey**, commonly a screen. It may include one field or many (e.g. 15 fields on one screen); fields are not automatically individual steps.
- **FR-021** A step has an input schema (possibly empty), output schema (possibly empty), and optional processing action. The same input type may be stored without further verification or checked immediately/later via synchronous or asynchronous integrations.
- **FR-022** V1 supports a **forward-only flow graph** with conditional branching. No backward edges, loops, or switching into separate subflows in v1. A runtime `WAITING` status is **not** a separate business-defined step.
- **FR-023** The engine orchestrates the **entire onboarding journey**, including eligibility decisions, customer choices, provisioning, and terminal completion/rejection; it is not limited to collecting customer data.
- **FR-012** Apply mandatory server-side anti-abuse checks before costly external operations; CAPTCHA/bot verification MUST be configurable on the flow so that no OTP is sent to an unverified client, including the first request from a new session/IP. The first provider is Google reCAPTCHA Enterprise, behind a replaceable provider interface; thresholds remain configurable. See `../../docs/security-requirements.md`.

### Requirements documented in earlier architecture discussion — reconfirm scope

- **FR-013** Secure onboarding session authorization and resumption with appropriate expiry.
- **FR-014** Validate user-submitted data against the currently active step schema.
- **FR-015** Restart/resume journeys and retrieve next required customer-facing step.
- **FR-016** Encrypt temporary sensitive data, enforce retention TTL, and manage safe disposal.
- **FR-017** Invalidate dependent downstream results when earlier answers change.
- **FR-018** Coordinate async connector invocation and waiting-state persistence reliably. A transactional outbox is merely an optional implementation example, **not a required design**; delivery guarantees and implementation remain open.
- **FR-019** Support waiting on user acknowledgment when a flow requires it.

### Security requirements — OTP and resource abuse (P1)

- **SEC-001** Treat every public client and pre-auth API request as untrusted; enforce session authorization and permissible step transitions on the server.
- **SEC-002** Evaluate admission policy before creating expensive durable work or calling chargeable services (SMS, KYC, provisioning). For SMS and email OTP, require a server-verified CAPTCHA/bot challenge earlier in the flow; whether every resend needs a fresh one is open. Never rely on IP/session reputation alone.
- **SEC-003** Use overlapping server-side throttles and quotas for destination phone (normalized), session, IP/network, device signals when available, and global/provider spend/concurrency. New session/IP MUST NOT bypass destination/global protection. Thresholds are configurable, not universal constants.
- **SEC-004** Enforce resend cooldowns and progressive throttling; do not automatically impose long phone-number lockouts that an attacker can weaponize against legitimate customers.
- **SEC-005** OTPs MUST be generated server-side, stored as non-plaintext verifier material, expire rapidly, and be single-use. Track send quotas and failed verification attempts independently.
- **SEC-006** Validate CAPTCHA tokens server-side, including expiry, one-time use, action/hostname binding when supported. Reject replay and fail closed for required challenges.
- **SEC-007** Use generic public responses where account/phone existence could be inferred; do not leak OTPs, secrets, or raw sensitive identifiers into logs.
- **SEC-008** Implement a global cost circuit breaker and provider-side spend/destination controls when supported; alert on anomalous sends and spend.
- **SEC-009** Apply strict request-size limits, endpoint authorization, abuse monitoring and relevant gateway/WAF controls. Risk scoring and mobile attestation MAY strengthen defenses but are not substitutes for baseline controls.
- **SEC-010** Verify defenses with tests for fresh-session + fresh-IP SMS flooding against a single destination, distributed floods across destinations, CAPTCHA replay, resend bursts, brute-force guesses, and provider failures.

- **SEC-011** Support configurable server-defined honeypot fields in public onboarding forms; reject or challenge unexpected nonempty values before advancing a step or triggering costly operations, with protections against autofill/accessibility false positives.
- **SEC-012** Support configurable minimum elapsed time from server-side step availability to submission; too-fast submissions MUST be blocked or challenged before costly actions. Do not trust client-reported timing.
- **SEC-013** Support different CAPTCHA experiences/providers (image selection, checkbox, passive/invisible) behind server-side validation.

Security rationale, configuration knobs, and unresolved choices: `../../docs/security-requirements.md`.

## Business-defined step examples

- Personal information screen: name, address, gender, and other fields; store for subsequent steps, without requiring an immediate external verification.
- Phone or email collection screen: store submitted contact information; a challenge on the same step sends a code and verifies it before the step completes.
- Document-upload screen: accept passport, driving license, or other files; validation may execute now (sync or async) or in a later step.
- National identifier screen: BSN, SSN, etc.; verification may be sync or async based on the integration.
- System step without a customer-facing screen: issue a risk assessment or provisioning action; it may continue immediately or enter `WAITING`.

A business screen containing 15 fields is one step; a one-field BSN screen is also one step. For phone verification, the agreed model is **one business step with an OTP challenge**: the customer submits the number, the app initiates the challenge and confirms it with the received code. The mobile app communicates only with the onboarding API. No direct mobile-to-provider integration or client-provided verification JWT is required.

## Example journey (illustrative, not normative)

Choose service -> phone OTP -> additional questions -> risk command -> wait for assessment -> select eligible product -> create CRM entity -> create account -> issue virtual card -> complete.

### Phone verification acceptance criteria (revised 2026-11-29)

Details, errors and limits are in the [challenge design](challenge-design.md).

- The customer submits a phone number. The engine validates it and keeps the step `PENDING` with a new `challengeId`.
- The app initiates the challenge with one of the offered types. The provider sends only to the number in the saved input, subject to its send limits and SMS budgets.
- The app confirms with the proof through the onboarding API. When it passes, the step completes and the flow advances.
- A wrong proof answers 400 `CHALLENGE_FAILED` and the step stays pending. The provider owns attempt limits; when they run out the step fails with 400 `CHALLENGE_EXPIRED`. Avoid exploitable blanket phone-number lockouts.
- A technical error answers 500 `CHALLENGE_UNAVAILABLE`, or passes the step through when the flow sets `passThroughOnTechnicalError`. We never answer with 502, 503 or 504.
- Do not blindly forward request headers or arbitrary external response fields to the client. Outbound inputs, headers, credentials and exposed output attributes are allowlisted or mapped; never expose secrets.

### Agreed step action model (2026-11-15)

- A business step defines its input/output and optionally an external action; a pure storage step requires no external call.
- REST actions invoke a configured, allowlisted endpoint synchronously; async actions invoke a configured customer-owned **REST connector**, persist its polling ID, and poll that REST connector until completion while the step is in durable `WAITING` state. Broker integration is outside the engine.
- A step may initiate a configured action when its customer input is successfully submitted and any challenge on it has passed.
- Steps evaluate forward-only transitions on completion, using appropriately scoped/mapped integration outputs; no arbitrary client-supplied integration URLs or unfiltered response propagation.
- The flow must support a successful and an unsuccessful ending, each a terminal step. On completion the app receives `step.type = COMPLETE_ONBOARDING`; on rejection `step.type = REJECT_ONBOARDING`, each with `action.type = NONE`. Both are HTTP 200 with a generic flow-defined `payload` telling the app or user what to do next.

## Non-goals / not decided

- A mandatory Temporal workflow per signup is **not** a decision.
- The core engine does not need to choose or implement a message broker. No commitment to a specific WAF. The CAPTCHA provider is replaceable, not a permanent dependency. (Language and database are decided: see the decision log.)
- No requirement that all adapters be configurable without any code.
- `COMPLETED` represents successful completion of the configured end-to-end onboarding journey, including any configured provisioning activities. The earlier data-collection-only scope is superseded by this decision.

## Cross-cutting acceptance gates

- Deterministic behavior under retries, duplicates, concurrent calls, and reordered callbacks.
- No PII in operational logs/events by default; explicit authorization and minimization required for access.
- Restart and recover an in-flight asynchronous step without double-dispatch.
- Documented threat model before exposing public endpoints.

## Open clarifications

See `../../docs/open-questions.md` for prioritized decisions; this document MUST be updated as they are resolved.

### Agreed client request/response contract (2026-11-15)

- The client interacts with **only the onboarding API**, which controls and validates step progression.
- Step submission request has `stepId`, `session` and `userInput` (a JSON object conforming to the previously returned complete step schema).
- Successful response contains `session` (refreshed JWT), `step` (`id`, `type`, optional `payload`) and `action` (what the app does next: `SUBMIT_INPUT` with the complete JSON Schema of the form, `INITIATE_CHALLENGE`, `CONFIRM_CHALLENGE` or `NONE`). `WAIT` is not produced yet.
- No top-level `status`; JWT `exp` is not duplicated as `expiresAt`. Session renewal uses bounded sliding expiry; issuer/claims and concurrent refresh policy remain open.
- Business rejection is a `REJECT_ONBOARDING` step. Unrecoverable technical failures return a **different error payload** with HTTP error status and **no `step` or `action`**; incorrect OTP can remain a recoverable validation error on the same step.
- `WAIT` is a response indicating an async operation is incomplete, with optional `retryAfterSeconds`. The app polls the next-step endpoint.
- No mandatory step execution ID / idempotency key at this stage; duplicate-submission specifics deferred.
- Integration request/response mapping belongs in internal company flow configuration, not mobile-facing step schema. See `contracts/README.md`.


### Forward branching expression

- Each step has at most one outgoing transition. It is either `{"from": "a", "to": "b"}` or one branching transition, `{"from": "a", "if": "<CEL>", "then": "b", "else": "c"}`, so the whole decision is one logical step.
- Conditions use **CEL (Common Expression Language)**, evaluated against server-held data, not arbitrary executable code. The context is `stored.<stepId>.input` and `stored.<stepId>.result` for every completed step, and `result`, the mapped result of the step being left. The raw answer of a third party is not available to conditions; a flow maps the fields it needs into `result`. Example: `{"from":"phone","if":"stored.phone.input.number.startsWith('+31')","then":"domestic","else":"foreign"}`.
- Conditions are compiled and type-checked when a flow loads, so a bad condition, an unknown name, a non-boolean result or an unknown target refuses the flow. A condition that cannot be evaluated at runtime, for example a missing field, is a flow bug and ends the onboarding as `FAILED`.
- The library is Google CEL-Java 0.13.1. Newer versions need a newer protobuf than the Quarkus platform pins.
- All referenced steps must exist and move forward; loops and backward transitions are out of scope for v1.
- Invalid OTP attempts, integration retries and async timeouts are execution or error policies, not branching transitions.

### Async correlation and integration propagation (agreed 2026-11-15)

- **FR-024** Each onboarding session has a unique `onboardingId` claim in its trusted session JWT. The engine validates the JWT, extracts the ID, and uses it as the database session lookup/correlation key. Never trust a separately supplied ID in place of the validated claim.
- **FR-025** Propagate `X-Onboarding-ID` from that trusted value to every outbound REST call, including asynchronous connector start/poll requests.
- **FR-026** Async REST connector results must be authenticated and associated with the correct onboarding, saved polling ID and pending step before advancing. Handle stale/late results and timeout outcomes safely; exact mechanisms remain to be designed.

### Step notifications to external systems (added 2026-11-22)

- **FR-027** When a step submission is saved, the engine MUST be able to passively inform external systems about it (step, status, `onboardingId`, `submission_version`, timestamp). This is notification only, separate from the REST `integration` that is part of the onboarding logic: it never influences the journey, and a slow or failing receiver MUST NOT block, fail or delay the onboarding. Payloads exclude sensitive user input by default. **OPEN:** delivery mechanism (webhook, broker through a customer bridge, outbox), per-flow configuration, retry and ordering guarantees, and the receiver authentication.

### Session expiration and resumption (agreed)

- Each onboarding session has a server-enforced expiration and temporary storage lifetime. Proposed default: **1 hour**, configurable per deployment/flow.
- Completing a step extends that session expiration by a configurable duration (sliding expiration). A successful API call may return a refreshed `session.jwt` as already specified; this does not by itself guarantee that persistent session data still exists.
- At session expiration, all onboarding session data, including step-attempt history and sensitive inputs, is deleted according to the deletion policy. Required external audit/retention records, if any, need a separately defined lawful retention boundary.
- Resume: verify the session JWT including its expiry, extract the trusted `onboardingId` and retrieve the onboarding; then resolve the next step. If the JWT is invalid or expired, or the onboarding is missing, reject resumption (not a new onboarding).
- Expired async callbacks must not recreate deleted sessions.

## Revisiting earlier steps (agreed conceptual behavior)

- The configured business flow is forward-only: no backward edges or loops.
- The client may offer Back navigation to an earlier completed business step when allowed. This is not a backward flow transition.
- Resubmitting an earlier step records a new attempt with integer `submission_version`, timestamp, input and status; the latest valid attempt is effective.
- Resubmission invalidates subsequent step executions/results, which must be recalculated or re-executed as the flow proceeds forward again. Previous attempts remain in history.
- **Point of no return (design pending):** An irreversible step (e.g., opening a bank account) must prevent navigating back beyond a defined boundary to avoid replaying irreversible actions. The schema syntax and enforcement rules are not yet decided.

### Multiple flow types (agreed)
- The engine serves organizations in any industry, not only banks. It supports multiple configured onboarding flows simultaneously (e.g., retail account creation, insurance enrollment, personal banking).
- Each flow definition declares a `type` identifying the business journey category. The type is separate from the flow definition ID and its immutable version.
- At onboarding start, the **client app explicitly supplies the flow `type`**. The engine resolves the corresponding configured flow. Server-side authorization/allowlisting and ambiguity when multiple active definitions share a type remain to be designed.

### Agreed async connector architecture (2026-11-15)

- All external engine actions use REST. For asynchronous work, a customer-owned connector bridges REST to whichever broker or background system the customer uses.
- The engine starts the operation via REST, receives a polling ID, stores it with the pending step, and polls the connector from the backend (independent of mobile next-step polling).
- A final HTTP `200` means success; explicitly mapped response fields can inform flow conditions or the step's `payload`. Final error responses follow configured rejection vs technical-failure rules.
- **OPEN:** Should a pending poll return HTTP `202 Accepted`, another status, or a status field? Do not assume `202` is mandatory.


### Flow example decisions (2026-11-16)

- A flow JSON definition MUST have exactly one step with no incoming transition; that step is the first step and MUST be a `USER_INPUT` step. The engine MUST NOT infer it from array ordering.
- Step submission history uses the field name `submission_version` (integer, incremented per submission attempt for that step within an onboarding). This is distinct from flow/schema definition versioning and database migration versions.
- CAPTCHA/bot verification MUST be enforced before initiating SMS **or email OTP/verification delivery**, including the first attempt. The backend enforces it; frontend display alone is insufficient.

## Flow progression and challenges (revised 2026-11-29)

- **FR-FLOW-001:** A single resolver MUST determine what step to return from the configured flow and the persisted state/completion history; it MUST reject submissions that violate the allowed sequence.
- **FR-FLOW-002:** A challenge MUST be part of an input step, offered through the same step's `action` and verified server-side. The step is completed only after it. No second security service selects or inserts a step.
- **FR-FLOW-003:** Each submission of a step with a challenge needs its own challenge. Later token expiry does not revoke a completed step.
- **FR-FLOW-004:** Protected SMS/email delivery MUST be reachable only after a CAPTCHA challenge earlier in the flow, while rate limits and spending caps remain separately enforced.
- **FR-FLOW-005:** On an incomplete async step the resolver returns `WAIT`; no forward transition is taken before successful completion.

**Illustrative sequence:** `welcome (CAPTCHA) → phone (OTP challenge) → address → risk`.

Transitions are declared separately at the flow level; the `steps` array describes step behavior.

### Optional step integration (agreed 2026-11-16)
- **FR-INT-001:** Every step defines its user-facing input using a JSON Schema where applicable. `integration` is **optional**; steps without an external call omit it entirely.
- **FR-INT-002:** When present, `integration` contains `type` (`sync-rest` or `async-rest`), `mapping`, and `connectivity` (REST URL, path, headers, payload and method as applicable).
- **FR-INT-003:** The client receives the step schema, not internal integration configuration.


## Step types and challenges (revised 2026-11-29)

- Step types are `USER_INPUT`, `INTERNAL`, `COMPLETE_ONBOARDING` and `REJECT_ONBOARDING`. `INTERNAL` is never shown to the mobile app; `WAIT` is a response, not a step type. The first step is the step with no incoming transition and the onboarding is created when it succeeds.
- A `USER_INPUT` step can have a `challenge`: the `options` (`type`, `provider`) the user chooses from, and `passThroughOnTechnicalError`. It needs a `schema` or a `challenge`.
- A challenge takes two calls, initiate and confirm. See the [challenge design](challenge-design.md).
- `integration` is optional and, when present, defines `type`, `mapping` and `connectivity`. On a step with both, the challenge runs first.

### Async risk resolution into a terminal step (agreed)

When an async risk step is waiting, the mobile continues polling the next-step endpoint and receives `WAIT` until completion. When the result arrives, the flow resolver evaluates transitions. The resolver selects the terminal step: `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`. Both return the standard HTTP 200 response with that `nextStep.type` and the step's `payload`.

## Canonical flow example (agreed conceptual baseline)

The authoritative example is `examples/flow.json` with documented assumptions in `examples/README.md`: a welcome step with a CAPTCHA challenge, phone input with an OTP challenge, address, an internal async risk step, then completion or rejection. Exact connector request/response mapping details remain implementation design, not architecture blockers.

## Future enhancement candidates (not in v1 scope)

- **Flow visualization:** Render the configured flow as a diagram showing business steps, CAPTCHA/OTP challenges, integrations, and CEL conditional transitions; optionally overlay live session progress. Visualization is a potential future feature, **not a v1 requirement**.
- **Live flow editing/publishing:** Consider editing and publishing flows without redeployment in a later release. **V1 loads flows on demand; a new version is used by new onboardings within the cache lifetime, without a restart.**
