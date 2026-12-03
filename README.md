# Onboarding BFF

A configurable, industry-agnostic onboarding engine. A client app (mobile or web) talks to one generic API; the server decides which step comes next, based on a flow defined in JSON. A step can require a challenge (such as CAPTCHA or a one-time code) and can call external REST services (such as risk checks). Both are declared per step in the flow; in-house challenge providers read their settings from the application config.

**Status:** the flow engine is in progress. An onboarding can be started and resumed. Start creates nothing: the onboarding is created when the first step succeeds, and until then the first step is answered from the encrypted session. `USER_INPUT` steps can be submitted and resubmitted, and reaching a terminal step marks the onboarding `COMPLETED` or `REJECTED`, after which no step can be submitted. A step with one CAPTCHA challenge completes through initiate and confirm calls. Steps of another type, or offering more than one challenge, answer `501 Not Implemented`. The final step can call a third party ([integrations](docs/integrations.md)); other integrations cannot be run yet.

Flows are rows in the `flow_definitions` table, one per type and `version`. A new onboarding uses the highest version of its type; that choice is cached for 10 minutes (`FLOW_CACHE_LIFETIME`). An onboarding stores the type and version it started with and stays on them. To change a flow, insert a row with a higher version; never edit a stored one. A flow is validated when loaded: an invalid newest version is skipped, with an error log, in favor of the previous one. If no version is valid, starting that type fails with HTTP 500.

## Endpoints

Base URL: `http://localhost:8099`

| Endpoint | Purpose | Status |
|---|---|---|
| `POST /api/v1/onboardings` | Start an onboarding for a flow `type` | Working |
| `POST /api/v1/onboardings/next-step` | Get the current next step; also used to poll while a step is `WAIT` | Working; `WAIT` is not produced yet |
| `POST /api/v1/onboardings/steps` | Submit the user input (`userInput`) for the current or an earlier completed step | `USER_INPUT`, with at most one challenge option; others return `501` |
| `POST /api/v1/onboardings/challenges/initiate` | Initiate the pending challenge | Working |
| `POST /api/v1/onboardings/challenges/confirm` | Confirm it with the user's proof | Working; every answer other than passed is `CHALLENGE_FAILED` |
| `GET /swagger` | The OpenAPI contract | Working |
| `GET /q/health` (`/live`, `/ready`, `/started`) | Health checks; readiness includes the database | Working |
| `GET /q/metrics` | Prometheus metrics | Working |

Requests carry `session` (an encrypted JWT), `stepId`, `userInput` and `additionalAttributes`. Successful responses return `session` and `nextStep`. `additionalAttributes` are accepted but not used or returned yet ([future work](docs/additional-attributes.md)). Failures return a separate `{ "error": { "code", "message" } }` body and never contain `nextStep`. The full contract is in [`src/main/resources/META-INF/openapi.yaml`](src/main/resources/META-INF/openapi.yaml).

| Error | Status | Meaning |
|---|---|---|
| `INVALID_REQUEST` | 400 | Malformed body or missing fields |
| `UNKNOWN_FLOW_TYPE` | 400 | No flow of that type |
| `INVALID_INPUT` | 400 | `userInput` does not match the step schema |
| `CHALLENGE_FAILED` | 400 | The challenge was not passed, or the type is not offered; the app may try again |
| `CHALLENGE_NOT_FOUND` | 404 | The challenge is unknown or was replaced; the app must not retry it |
| `INVALID_SESSION` | 401 | The session is invalid or expired |
| `ONBOARDING_NOT_FOUND` | 404 | The onboarding no longer exists |
| `STEP_NOT_ALLOWED` | 409 | The step is neither next nor an earlier one that still counts, or the onboarding has ended |

An onboarding that has ended (`COMPLETED` or `REJECTED`) accepts no changes: submitting a step and initiating or confirming an unpassed challenge answer 409 `STEP_NOT_ALLOWED`. This also holds for a request that was already being processed when the onboarding ended.

Initiating or confirming a challenge that has already passed answers 200 with the current step, without calling the provider or changing anything, so a lost response can be repeated.
| `NOT_IMPLEMENTED` | 501 | The step cannot be submitted yet |
| `INTEGRATION_UNAVAILABLE` | 500 | A third party called by the final step did not answer well; try again |

### Known gaps

- Challenge errors are not yet told apart, pass-through is ignored, and a step can offer only one challenge (M019).
- A `USER_INPUT` step needs a `schema` or a `challenge`; with only a challenge it asks for nothing.

## Code layout

Under `src/main/kotlin/onboarding/bff`:

| Package | Contents |
|---|---|
| `api` | REST resource and exception mappers |
| `core/onboarding` | `OnboardingService` |
| `core/flow` | `Flow`, parser, validator, resolver, registry |
| `core/steps` | Step handlers |
| `core/challenges`, `core/integrations` | Challenge provider interface, integration executor |
| `integrations/recaptcha`, `integrations/rest` | Google reCAPTCHA provider, REST client for integrations |
| `core/exceptions` | Business exceptions |
| `persistence` | `FlowRepository`, `OnboardingRepository` |
| `security` | Encrypted session |

Endpoints are blocking Kotlin on virtual threads.

## Logging

`onboarding.bff` logs at `DEBUG` (set in `application.yml`).

- Each API call puts the `onboardingId` into the log context (MDC) first: start generates it, the other calls read it from the verified session. Lines logged before that, rejected sessions and malformed requests have it empty.
- Key methods log their input when entered and their result before returning.
- The REST layer logs every request and response in full, **including session JWTs, user input and additional attributes**. These logs hold personal data and usable sessions.
- Below the REST layer, user input appears as field names only. Credentials are never logged.
- A thrown exception is logged by its exception mapper, not where it is thrown. A rejected session also names the cause, for example `TokenExpiredException`.

## Run it locally

Prerequisites: JDK 25 and Podman with `podman-compose` (or Docker with compose).

```sh
cp .env.example .env         # the two secrets; git-ignored
podman machine init          # once
podman machine start         # after each reboot
podman compose up -d         # PostgreSQL on localhost:5432
./gradlew quarkusDev         # starts the service; database migrations run on startup
```

Run the tests with `./gradlew test` (they start their own PostgreSQL with Testcontainers; use `./gradlew cleanTest test` to force a re-run). `./gradlew build` also validates the OpenAPI contract and handles formatting (see below). The build needs Podman running, because jOOQ code is generated from a temporary PostgreSQL. Stop the database with `podman compose down`.

If Testcontainers cannot find Docker when using Podman:

```sh
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
```

## Try it locally

See [`local-test/`](local-test/README.md) for an end-to-end test with a demo flow and a Postman collection.

## Challenges

A `USER_INPUT` step can have a `challenge` with a list of `options` (`type`, `provider`) and `passThroughOnTechnicalError`. Challenges run on steps with one option, the first step included; see the [challenge design](docs/challenge-design.md) and the [local test](local-test/README.md).

| Provider | Settings |
|---|---|
| `RECAPTCHA_GOOGLE` | `RECAPTCHA_PROJECT_ID`, `RECAPTCHA_SITE_KEY` and `GOOGLE_APPLICATION_CREDENTIALS` (service account file with the reCAPTCHA Enterprise Agent role). Action and minimum score are in `application.yml`. |

Set all three or none. An incomplete set stops the startup. With none, flows using the provider are invalid.

## Formatting

Spotless with ktlint formats Kotlin (rules in `.editorconfig`, 120 characters per line). Enable the pre-commit hook once per clone; it formats the staged files:

```sh
git config core.hooksPath .githooks
```

Local builds format the code automatically. In CI, `./gradlew build` only checks and fails on unformatted code.

## Documentation

The [first-step lifecycle and two-phase challenge flow](docs/challenge-design.md) are implemented for one CAPTCHA option per step.

- [`docs/integrations.md`](docs/integrations.md): calling a third party from the final step.
- [`docs/`](docs/): product requirements, architecture, security requirements, decisions, and [open questions and limits to revisit](docs/open-questions.md).
- [`specs/001-scaffold/`](specs/001-scaffold/): the scaffold feature (tasks and acceptance results).
- [`specs/002-flow-engine-mvp/`](specs/002-flow-engine-mvp/): the flow engine feature.
