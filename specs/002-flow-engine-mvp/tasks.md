# Tasks — Feature 002: Flow engine MVP

**Status:** In progress.

- [x] **M001** Validate and load flow JSON (on first request per type, then cached), including unique IDs, step types, schemas, forward-only transitions, a single derived entry step and terminal steps (`COMPLETE_ONBOARDING`, `REJECT_ONBOARDING`) with no outgoing transitions.
- [x] **M002** Store an onboarding and resolve the next step from the validated JWT and the history of completed steps. Start and next-step are real; a resubmitted step invalidates the steps completed after it.
- [x] **M003-1** Submit a `USER_INPUT` step: the `stepId` must be the next step; store a `COMPLETED` submission and return the next step.
- [x] **M003-2** Validate `userInput` against the step's JSON Schema; invalid input returns 400 `INVALID_INPUT` and stores nothing.
- [x] **M003-3** Reject a `stepId` that is not the next step with 409 `STEP_NOT_ALLOWED`. Delivered with M003-1.
- [x] **M003-4** Allow resubmitting an earlier completed step with the next `submission_version`.
- [x] **M003-5** Answer 501 for `CHALLENGE` and `INTERNAL` steps until their handlers exist (M005, M006). Delivered with M003-1: a step type without a handler answers 501.
- [ ] **M012** Pin an onboarding to the flow it started with: store `flow_definition_id` on the onboarding (Liquibase migration, removing existing onboardings that have none), load the flow by that ID on later calls even when it is no longer active, and treat stored flow rows as immutable. Test: activate a new version halfway through an onboarding.
- [ ] **M004** Record attempts that reach a step handler and do not complete (wrong OTP, CAPTCHA failure, integration error, pending) with a `status`. Input rejected by schema validation is not recorded.
- [ ] **M005** Implement `USER_INPUT` and `CHALLENGE` step handlers; optional integration execution when invoked.
- [ ] **M006** Integrate Turnstile CAPTCHA verification and return public provider configuration from the **CAPTCHA flow step** to mobile; resolve the server-side secret by reference, not from hardcoded provider-specific application YAML.
- [ ] **M007** Add a **generic** sync REST executor using each step’s `integration.type`, `integration.mapping`, and `integration.connectivity` **from flow JSON** for OTP initiation and confirmation; include safe secret lookup and `X-Onboarding-ID`. Do not create OTP-specific or async-connector-specific application configuration.
- [ ] **M008** Enforce CAPTCHA-before-SMS flow progression plus destination/global rate limits and cost controls.
- [ ] **M009** Implement configurable retry/attempt behavior for OTP validation and consistent error envelopes.
- [ ] **M010** Implement bounded sliding session JWT refresh, expiry and secure data cleanup.
- [ ] **M011** Record reaching a terminal step on the onboarding (`COMPLETED` / `REJECTED`) and refuse further submissions, plus end-to-end REST Assured/Testcontainers tests. Terminal steps are already returned as HTTP 200 with their generic `payload`. Done so far: marking `COMPLETED`. Remaining: marking `REJECTED`, and refusing submissions after the end (the final step currently answers 501).

## Subsequent slice (not committed to this first MVP)

Address collection, async REST connector polling with durable WAIT, CEL-based risk branching, irreversible-step policy, visualization and live editing.
