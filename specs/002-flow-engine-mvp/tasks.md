# Tasks — Feature 002: Flow engine MVP

**Status:** In progress.

- [x] **M001** Validate and load flow JSON (on demand, then cached), including unique IDs, step types, schemas, forward-only transitions, a single derived entry step and terminal steps (`COMPLETE_ONBOARDING`, `REJECT_ONBOARDING`) with no outgoing transitions.
- [x] **M002** Store an onboarding and resolve the next step from the validated JWT and the history of completed steps. Start and next-step are real; a resubmitted step invalidates the steps completed after it.
- [x] **M003-1** Submit a `USER_INPUT` step: the `stepId` must be the next step; store a `COMPLETED` submission and return the next step.
- [x] **M003-2** Validate `userInput` against the step's JSON Schema; invalid input returns 400 `INVALID_INPUT` and stores nothing.
- [x] **M003-3** Reject a `stepId` that is not the next step with 409 `STEP_NOT_ALLOWED`. Delivered with M003-1.
- [x] **M003-4** Allow resubmitting an earlier completed step with the next `submission_version`.
- [x] **M003-5** Answer 501 for `CHALLENGE` and `INTERNAL` steps until their handlers exist (`CHALLENGE` handled since M005). Delivered with M003-1: a step type without a handler answers 501.
- [x] **M012** Pin an onboarding to the flow version it started with: store `flow_version` beside `flow_type` (Liquibase migration: removes existing onboardings, allows one flow row per type and version, drops `active`). New onboardings use the highest valid version, cached for a configurable 10 minutes. Test: add a newer version halfway through an onboarding.
- [x] **M004** Save attempts that reach a provider in `step_submissions` with a `status` (see the CAPTCHA plan below). Input rejected by schema validation is not recorded.
- [x] **M005** Add the `CHALLENGE` step handler and the challenge provider interface (see the CAPTCHA plan below).
- [x] **M006** Verify CAPTCHA with Google reCAPTCHA and return its public settings to the app (see the CAPTCHA plan below).
- [x] **M007** The generic `REST` challenge provider: a challenge option with provider `REST` carries an `initiate` and a `confirm` call in the flow, run through the integration client; the saved input, the `challengeId` and the user's proof are available to the requests; a `confirm` rule's `outcome` decides passed, failed or error. See [integrations](../../docs/integrations.md).
- [x] **M021** Integrations: a `sync-rest` integration on any step but the first, called whenever the step is returned, its answer mapped by per-status rules into the step's `payload`; `${}` values, secrets from the environment, retries on timeouts and 5xx set in the flow, 500 `INTEGRATION_UNAVAILABLE`, and a WireMock third party in the demo. See [integrations](../../docs/integrations.md).
- [ ] **M008** Enforce CAPTCHA-before-SMS flow progression plus destination/global rate limits and cost controls.
- [ ] **M009** Consistent error envelopes for challenge outcomes. Retry and attempt limits belong to the challenge providers (see the [provider contract](../../docs/challenge-provider-contract.md)).
- [ ] **M010** Implement bounded sliding session JWT refresh, expiry and secure data cleanup.
- [x] **M011** Record reaching a terminal step on the onboarding (`COMPLETED` / `REJECTED`) and refuse further submissions with 409 `STEP_NOT_ALLOWED`, plus end-to-end REST Assured/Testcontainers tests. Terminal steps are returned as HTTP 200 with their generic `payload`.
- [ ] **M013** Harden CAPTCHA (later): send the user's IP address and user agent with the assessment, reject tokens created before the challenge was initiated, and check the token's website host name.
- [x] **M014** Flow format: add the `challenge` block (`options` with `type` and `provider`, `passThroughOnTechnicalError`) to input steps; remove the `CHALLENGE` step type; update the flow schema, validation, examples and fixtures. The `START` step type this task introduced was removed by M022.
- [x] **M016** CAPTCHA on an input step, end to end: `PENDING` steps with `challenge_id` on `step_submissions`, initiate and confirm endpoints, the Google provider moved to them, failed attempts no longer stored, and a local web page. Any answer other than passed is 400 `CHALLENGE_FAILED`, an unknown or replaced challenge 404 `CHALLENGE_NOT_FOUND`; a step with more than one option answers 501.
- [ ] **M019** Other challenge outcomes: 500 on technical errors (never 503), pass-through, expired, refused, wrong type, several options (decide how confirm finds the chosen provider), resuming a pending challenge, and passing step input and initiate data to providers.
- [x] **M017** CAPTCHA before anything is saved: state in an encrypted session (JWE, AES-256-GCM), 10 minutes to complete it, initiate and confirm of any passed challenge return the current step. Built on a `START` step, replaced by M022. Includes the former M015 and M020.
- [x] **M022** First-step lifecycle: the `START` type is removed; start creates nothing and returns the first step with an encrypted session; the first step, with its challenge, input (at most 4 KB) and later its integration, is run by the orchestration, and the onboarding and the step row are created when it succeeds. A `USER_INPUT` step may have no `schema` when it has a `challenge`. See the [challenge design](../../docs/challenge-design.md).
- [ ] **M023** Accepted screens (terms and conditions, "I am over 18"): a step the user only confirms, saving what the step's config says (for example the terms version shown), not what the client sends, so there is a trustworthy consent record. Needs a `persist` section in the step config.
- [ ] **M024** Rich onboarding model, in small steps with the API tests as the safety net: (1) done: `Flow` took over the behaviour of `FlowResolver` (`nextStep`, `submit`, `submitFirst`), and the step and challenge models answer their own questions; (2) a `StartedOnboarding` object loaded by a repository holds the rules for an existing onboarding (ended never changes, replaced challenge 404, passed challenge returns the current step) and the service only loads, calls and saves; (3) an `UnstartedOnboarding` object, working from the session, holds the first-step rules and hands over a `StartedOnboarding`. Do after the integrations are merged.
- [ ] **M025** Flow validation as one load-time pipeline: a `FlowLoader` runs the schema, the graph checks and `FlowCheck` beans (providers, integration placeholders and environment variables, integration `url`, supported type), collects every problem, and also checks the newest flow of each type at startup.
- [x] **M026** Run `INTERNAL` steps: the engine runs each `INTERNAL` step it reaches (a sync REST integration, with its own row and result) right after the previous step completes, and on resume, until a visible step; `if` / `then` / `else` CEL conditions over `stored` and `result`; permanent failures end the onboarding as `FAILED`. See [integrations](../../docs/integrations.md).
- [x] **M029** Request templates read the data collected so far: `${stored.<stepId>.input.<field>}` and `${stored.<stepId>.result.<field>}` in any integration, including `INTERNAL` steps; checked when the flow loads. See [integrations](../../docs/integrations.md).
- [ ] **M027** `async-rest` for `INTERNAL` steps: the call is started, the step stays pending, and the app gets `WAIT` until the result arrives.
- [ ] **M028** Replace the `next-step` call with `resume`, taking the same session JWT; it never returns an `INTERNAL` step.

## First step and two-phase challenges (M014 to M019)

Agreed 2026-11-29. The full design, sequence diagrams, example messages, errors and limits are in the [challenge design](../../docs/challenge-design.md). Follow [the testing strategy](../../docs/testing-strategy.md).

## CAPTCHA challenge plan (M004, M005, M006)

Delivered, kept as a record. M014 removed the `CHALLENGE` step type, so CAPTCHA runs again since M016, as described in the [challenge design](../../docs/challenge-design.md).

Agreed 2026-11-29. Replaces the earlier Turnstile choice (ADR-012) and, for in-house providers, the rule that provider settings live only in flow JSON.

### Flow

- Every `CHALLENGE` step requires `challengeType` and `provider`.
- Required `passThroughOnTechnicalError` (no default).
- An unknown provider makes the flow invalid.
- Remove the `initiate-otp` challenge from the example and test flows; OTP is not defined yet.

### Providers

- Each provider is a class behind a shared interface, selected by the step's `provider` name. Nothing loads code from configuration.
- A provider returns `PASSED`, `FAILED` or `ERROR`, with details.

### Google reCAPTCHA (`RECAPTCHA_GOOGLE`)

- Official Google SDK with a service account file. The account needs the reCAPTCHA Enterprise Agent role.
- Settings in `application.yml`, with values from the environment where needed: project ID, site key, credentials file path, action, minimum score (0.5). A `.env` entry does not reach the SDK by itself, so pass the credentials file path to it in code.
- A settings block that is present but incomplete fails the startup.
- Without a settings block the service starts, and flows using this provider are invalid.
- The app receives `challengeType`, `provider`, site key and action. The token is submitted as the step's `userInput`.

### Results

| Outcome | Response | Saved status | User moves on |
|---|---|---|---|
| Passed | Next step | `COMPLETED` | Yes |
| Invalid token, wrong action or low score | 400 `CHALLENGE_FAILED` | `FAILED` | No |
| Technical error, blocking | 500 `CHALLENGE_UNAVAILABLE` | `ERROR` | No |
| Technical error, pass-through | Next step | `PASSED_THROUGH` | Yes |

- Technical errors: timeout, network failure, Google server error, used-up quota, rejected credentials. All are logged as errors.
- `PASSED_THROUGH` counts as completed when resolving the next step.
- Provider details (such as score and reasons) go in a new `result` column. Challenge tokens are not stored: `input` is `{}`.

### Testing and documents

- API tests replace Google with an in-process fake.
- No local test page; a web page with the real integration comes later.
- Update the README, OpenAPI contract and decision log.

### Not included

Retry limits (M009), the generic `REST` provider (M007), Android and iOS keys.

## Subsequent slice (not committed to this first MVP)

Address collection, async REST connector polling with durable WAIT, CEL-based risk branching, irreversible-step policy, visualization and live editing.
