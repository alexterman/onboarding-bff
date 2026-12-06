# Conceptual Architecture

**Status:** Current direction; NOT a final deployment diagram.

```mermaid
flowchart TD
    C[Web / Mobile - untrusted] --> G[Gateway + admission controls]
    G --> API[Onboarding API / BFF]
    API --> E[Flow engine / sole logical progression owner]
    D[Immutable versioned JSON flow definitions] --> E
    E <--> DB[(Durable session + step state)]
    E --> X[Step executor adapters]
    X --> REST[REST / sync providers]
    X --> ASYNC[REST async connector]
    ASYNC --> BRIDGE[Customer-managed broker / background systems]
    ASYNC --> E
```

**What is important:** The API, flow controller and step executors can live in **one deployable application**. Separate logical responsibilities are not automatically microservice boundaries. Frontend polling does not perform backend retries.

## Four activity categories (may be freely interleaved)

1. Identity verification: phone/email OTP, KYC provider, selfie/document verification.
2. Customer data: identity attributes, residency, purpose/use-of-service questions.
3. Internal/external checks: fraud, risk, national registries and bank internal verification.
4. Approval, customer selection and provisioning: eligibility, account/subscription selection, CRM/core banking/account/card/settings.

The **business designer determines step boundaries** (one screen with one or many fields, or a backend activity). V1 flow definitions form a forward-only directed graph with conditional branches; WAITING is a runtime state. The engine orchestrates the full journey through provisioning and completion.

## Asynchronous step example

1. On reaching `assess-risk`, the engine makes a configured REST request to a customer-owned async connector.
2. The connector starts background work (Kafka, RabbitMQ, etc. are **outside** the engine) and returns a polling ID.
3. The engine stores the polling ID, marks the step waiting, and polls the connector independently of mobile polling. The mobile receives a `WAIT` instruction while pending (planned; not produced yet).
4. When the connector reports HTTP `200`, the engine stores mapped results and resolves the forward transition. Connector errors follow explicit business/technical failure policies.
5. Timeout or expiry must not revive an expired onboarding. **Open:** the exact HTTP status/payload indicating still-processing; `202 Accepted` is only a candidate.

## Security boundaries

Internet traffic -> gateway/admission -> authorized onboarding API -> flow engine -> allowlisted integrations. No client-selected arbitrary URL/activity; all transitions validated against the pinned flow version. OTP-based identity/access proof and CAPTCHA/bot resistance are different controls.

## Phone collection + verification example

Planned; see the [challenge design](challenge-design.md).

1. `phone` (the first step): a form with an OTP challenge, so nothing is saved for a client that fails it.
2. `phone` (`USER_INPUT`) with an OTP challenge: the mobile submits the phone number and the step stays `PENDING`.
3. The app asks to initiate the challenge. The provider sends the code to the number in the saved input, or refuses a different one.
4. The app confirms with the code, **only through the onboarding API**. The provider checks it and the step completes.
5. The provider owns codes, expiry, resends and attempt limits. Rate and spending limits apply independently.
6. The mobile does not integrate directly with the OTP service, supply a verification JWT or see provider names.

## What the database stores

The principle: **store only the business state needed for orchestration, recovery and downstream decisions. Logs are for diagnostics, not the database.**

Current behavior, in `step_submissions`:

- **`input`:** the validated data the user submitted, minus the fields a step lists in `storeConfig.ignoredFields`.
- **`result`:** business data the engine produced for the step, already mapped by the flow's response rules.
  - An `INTERNAL` step saves the fields its integration maps.
  - A challenge saves the fields its `confirm` call maps, when the confirmation passes.
  - A step the user submits without a challenge leaves `result` empty.
- **The raw answer of a third party is not saved.** Status, headers and body are transport details.
- **Routing and later steps read `input` and `result` only.** A value from an answer that a decision needs must be mapped into `result` by the flow.

See the [decision](decisions.md) for the reasons.

## Step execution model

- **Storage-only:** persist the schema-validated input and advance.
- **REST:** call allowlisted configured endpoint with explicit input/header mapping and retry/business response policy.
- **Async:** call a customer-owned REST connector to start background work, store the returned polling ID, and poll the connector while `WAITING`. No native broker client is required.
- **Terminal:** successful completion and rejection are terminal steps (`COMPLETE_ONBOARDING`, `REJECT_ONBOARDING`) with a generic `payload`; they have no outgoing transitions.

A customer-input step may require a challenge and may invoke an action before advancing. A challenge is part of its step, never a separately injected step; a step counts as completed only after its challenge. Independent spending, rate, and abuse limits still protect chargeable actions. A business step can contain one or many fields.


### Forward branching expression

- Each step has at most one outgoing transition. It is either `{"from": "a", "to": "b"}` or one branching transition, `{"from": "a", "if": "<CEL>", "then": "b", "else": "c"}`, so the whole decision is one logical step.
- Conditions use **CEL (Common Expression Language)**, evaluated against server-held data, not arbitrary executable code. The context is `stored.<stepId>.input` and `stored.<stepId>.result` for every completed step, and `result`, the mapped result of the step being left. The raw answer of a third party is not available to conditions; a flow maps the fields it needs into `result`. Example: `{"from":"phone","if":"stored.phone.input.number.startsWith('+31')","then":"domestic","else":"foreign"}`.
- Conditions are compiled and type-checked when a flow loads, so a bad condition, an unknown name, a non-boolean result or an unknown target refuses the flow. A condition that cannot be evaluated at runtime, for example a missing field, is a flow bug and ends the onboarding as `FAILED`.
- The library is Google CEL-Java 0.13.1. Newer versions need a newer protobuf than the Quarkus platform pins.
- All referenced steps must exist and move forward; loops and backward transitions are out of scope for v1.
- Invalid OTP attempts, integration retries and async timeouts are execution or error policies, not branching transitions.

## Agreed integration correlation (2026-11-15)

- `onboardingId` is the common correlation identifier for a journey. The engine **extracts it from the verified session JWT**, rather than trusting an independently supplied client value.
- Persist `onboardingId` as a lookup key in the onboarding database and associate all step state/pending actions with it.
- Add `X-Onboarding-ID: <onboardingId>` to **both sync and async connector REST calls**. The trusted JWT is the source of the identifier.
- The engine associates each connector polling ID with its onboarding session and waiting step. Connector authentication, poll intervals, expiration and retries require detailed design.
- Transactional outbox is a possible implementation pattern, **not selected**; broker publication and correlation belong to the customer connector, not the core engine.

## Session expiration and resume (agreed)

- Onboardings expire; configurable lifetime with **1 hour** as proposed default. Completing each business step moves the expiry forward by a configurable amount.
- The encrypted session (JWE) carries the trusted `onboardingId`. Resume validates the JWT, including its expiry (401 `INVALID_SESSION`), and looks up that onboarding (404 `ONBOARDING_NOT_FOUND`).
- On expiry delete the session and its session-scoped step/user data. Cleanup implementation and separation from legally required audit records are detailed-design questions.
- Expiry is enforced by the JWT `exp` only; `expires_at` is stored for cleanup. Refreshing a JWT cannot revive deleted data.

## Editing earlier data versus forward-only execution

A client Back action may reopen an earlier completed business step, without introducing backward edges into the configured flow graph. When the user resubmits that step, preserve its prior attempts and invalidate all subsequent step results; re-resolve the forward journey. A future **point-of-no-return** boundary must prevent edits that would re-trigger irreversible operations (e.g., already provisioned accounts). Boundary configuration and enforcement remain open design work.

## Industry-agnostic flow selection (agreed)
The engine is for any adopting organization, not banks only. Client applications specify the desired flow `type` at onboarding start. The engine uses that type to resolve a server-configured flow; it must not accept an arbitrary client-supplied flow definition. Authorization/validation policy remains to be specified.

## Entry step and version nomenclature

The first step of a flow is the single step with no incoming transition, independent of step array order. The onboarding is created when it succeeds. Step submission attempts use an incrementing integer `submission_version`, separate from flow definition versions and database migrations.

## Single flow controller and challenges

- The **sole flow resolver** reads the configured JSON graph (steps and transitions) and the persisted completed-step history to determine the current and next step, and rejects submissions that break the sequence.
- Incomplete async execution yields `WAIT`; only a successfully completed step permits forward advancement. Back navigation and resubmission invalidate later completions under the agreed rules.
- A **challenge** belongs to an input step. The step completes only after the challenge passes (or passes through on a technical error, if configured). Later provider-token expiry does **not** undo a completion.
- Rate limits, destination quotas, budget circuit breakers and other abuse controls remain independent safeguards, **not an alternative controller for the journey**.
- `transitions` live at flow level, separate from step definitions, and are interpreted by the single resolver.

### Step integration boundary (agreed 2026-11-16)
`integration` is optional on every step. A step can operate solely on user input; when present, an integration declares `type`, `mapping`, and `connectivity` for an external REST or async-REST connector. The engine must not require a connector for step types that need none.


## Canonical flow baseline — 2026-11-16

See `../specs/002-flow-engine-mvp/examples/flow.json` and its README. Step execution invokes its configured integration; transition routing is external to steps. The engine automatically executes internal work, returns only user-facing steps, and uses WAIT for async work. Conceptual architecture is complete; detailed connector mappings/wire formats are deferred.

## Current implementation (2026-11-28)

One Quarkus service. Blocking code on virtual threads. Logic in `core`, technical parts in `api`, `persistence` and `security`. `FlowRegistry` finds the newest valid flow of a type, or the version an onboarding started with, `FlowParser` checks its shape and creates a `Flow`, which checks its own graph; the result is cached. `FlowResolver` derives the effective history and the next step. See the [decision log](decisions.md).
