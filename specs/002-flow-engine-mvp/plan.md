# Implementation plan — 002 Flow engine MVP

**Status:** In progress; see [tasks](tasks.md).

## Design

- Kotlin/Quarkus single service, PostgreSQL/JSONB via jOOQ, Liquibase and generic OpenAPI API from feature 001.
- Load flow JSON on demand (newest valid version for a new onboarding, the stored version afterwards) and cache it; validate schema, ensure unique step IDs, resolvable forward-only transitions, one derived entry step, and terminal steps (`COMPLETE_ONBOARDING`, `REJECT_ONBOARDING`) as the only steps without outgoing transitions.
- Flow controller uses persisted history to determine next active step; step-specific JSON Schema validates `userInput`.
- Step handlers: `USER_INPUT` and `CHALLENGE`; integrations are optional per step and run when the step executes.
- External REST integration configuration is **exclusively per step in versioned flow JSON**: optional `integration` with `type`, `mapping` and `connectivity` (URL/path/method/headers/payload). **No named OTP, risk or async-connector configuration in `application.yml`.** In-house challenge providers read their settings from application config. Protected credentials are resolved via secret references; exact mapping grammar is an implementation choice.
- JWT identifies `onboardingId`; store every submission attempt with `submission_version`, timestamp and status, and manage expiration/deletion.
- Google reCAPTCHA Enterprise as the first challenge provider; OTP send/verification via configurable REST connectors, with multi-layer abuse/cost controls.
- Transition routing lives separately from steps; use CEL for conditional transitions when they are added.

## Build sequence

1. Flow parsing and strict structural validation. (done)
2. Onboarding persistence, session JWT and step history. (done)
3. Input-schema validation and unconditional transition resolver. (done)
4. CAPTCHA challenge integration (done), OTP initiation and confirmation.
5. API responses and error policies, security tests and end-to-end acceptance.
6. Later: address, async REST risk polling, CEL branching, cleanup worker and future enhancements.

**Testing:** follow [docs/testing-strategy.md](../../docs/testing-strategy.md): integration tests through the API with JSON fixtures; unit tests only as approved exceptions.

**Open choices:** exact connector payload/result mappings, pending status conventions, cleanup/polling scheduler, irreversible-step boundaries.
