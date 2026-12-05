# Development

## Flows

Flows are rows in the `flow_definitions` table, one per type and `version`. A new onboarding uses the highest version of its type; that choice is cached for 10 minutes (`FLOW_CACHE_LIFETIME`). An onboarding stores the type and version it started with and stays on them. To change a flow, insert a row with a higher version; never edit a stored one. A flow is validated when loaded: an invalid newest version is skipped, with an error log, in favor of the previous one. If no version is valid, starting that type fails with HTTP 500.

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
- The REST layer logs every request and response in full, **including session JWTs and user input**. These logs hold personal data and usable sessions.
- Below the REST layer, user input appears as field names only. Credentials are never logged.
- A thrown exception is logged by its exception mapper, not where it is thrown. A rejected session also names the cause, for example `TokenExpiredException`.

## Run the tests and the service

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

## Challenges

A `USER_INPUT` step can have a `challenge` with a list of `options` (`type`, `provider`) and `passThroughOnTechnicalError`. A step can have one option, the first step included, and a flow with more is refused when it loads; see the [challenge design](challenge-design.md) and the [local test](../local-test/README.md).

| Provider | Settings |
|---|---|
| `REST` | None: the `initiate` and `confirm` calls are in the flow, see [integrations](integrations.md) |
| `RECAPTCHA_GOOGLE` | `RECAPTCHA_PROJECT_ID`, `RECAPTCHA_SITE_KEY` and `GOOGLE_APPLICATION_CREDENTIALS` (service account file with the reCAPTCHA Enterprise Agent role). Action and minimum score are in `application.yml`. |

Set all three or none. An incomplete set stops the startup. With none, flows using the provider are invalid.

## Formatting

Spotless with ktlint formats Kotlin (rules in `.editorconfig`, 120 characters per line). Enable the pre-commit hook once per clone; it formats the staged files:

```sh
git config core.hooksPath .githooks
```

Local builds format the code automatically. In CI, `./gradlew build` only checks and fails on unformatted code.
