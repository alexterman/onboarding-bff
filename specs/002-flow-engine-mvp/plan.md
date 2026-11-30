# Implementation plan — 002 Flow engine MVP

**Status:** In progress; see [tasks](tasks.md).

## Design

- Kotlin/Quarkus single service, PostgreSQL/JSONB via jOOQ, Liquibase and generic OpenAPI API from feature 001.
- Load flow JSON on demand (newest valid version for a new onboarding, the stored version afterwards) and cache it; validate schema, unique step IDs, resolvable forward-only transitions, exactly one first `START` step, challenge blocks, and terminal steps (`COMPLETE_ONBOARDING`, `REJECT_ONBOARDING`) as the only steps without outgoing transitions.
- Flow controller uses persisted history to determine next active step; step-specific JSON Schema validates `userInput`.
- Step types: `START`, `USER_INPUT`, `INTERNAL` and the two terminal types. `START` and input steps can have a challenge; integrations are optional per step and run when the step executes, after the challenge.
- External REST integration configuration is **exclusively per step in versioned flow JSON**: optional `integration` with `type`, `mapping` and `connectivity` (URL/path/method/headers/payload). **No named OTP, risk or async-connector configuration in `application.yml`.** In-house challenge providers read their settings from application config. Protected credentials are resolved via secret references; exact mapping grammar is an implementation choice.
- The session identifies `onboardingId` (a signed JWT today, an encrypted one with M017); store every submission with `submission_version`, timestamp and status, and manage expiration and deletion.
- Challenges follow the [challenge design](../../docs/challenge-design.md) and [provider contract](../../docs/challenge-provider-contract.md): Google reCAPTCHA Enterprise first, OTP through a generic `REST` provider, with multi-layer abuse and cost controls.
- Transition routing lives separately from steps; use CEL for conditional transitions when they are added.

## Build sequence

1. Flow parsing and strict structural validation. (done)
2. Onboarding persistence, session JWT and step history. (done)
3. Input-schema validation and unconditional transition resolver. (done)
4. Challenges: flow format (done, M014), CAPTCHA on input steps (done, M016), other outcomes (M019), CAPTCHA on `START` (M017), `START` edge cases (M020), additional attributes (M018), `REST` provider (M007).
5. API responses and error policies, security tests and end-to-end acceptance.
6. Later: address, async REST risk polling, CEL branching, cleanup worker and future enhancements.

**Testing:** follow [docs/testing-strategy.md](../../docs/testing-strategy.md): integration tests through the API with JSON fixtures; unit tests only as approved exceptions.

**Open choices:** exact connector payload/result mappings, pending status conventions, cleanup/polling scheduler, irreversible-step boundaries.
