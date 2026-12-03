# Onboarding BFF

An onboarding engine. Your mobile or web app calls one generic API, and a flow defined in JSON decides which step comes next.

- **Flows as data:** steps, conditional transitions and versions live in the database; change a flow without changing code.
- **Challenges:** a step can require a CAPTCHA before it completes.
- **Integrations:** a step can call a third-party REST service and pass its answer to the app.
- **Safe to repeat:** an app can retry any call and gets the current result.

## Quickstart

Needs JDK 25 and Podman (or Docker) with compose.

```sh
cp .env.example .env
podman compose up -d            # PostgreSQL and a demo third party
./gradlew quarkusDev            # http://localhost:8099
```

In a second terminal, add the demo flow and start an onboarding:

```sh
./local-test/insert-flow.sh
curl -s localhost:8099/api/v1/onboardings -H 'Content-Type: application/json' -d '{"type": "DEMO"}'
```

The answer holds the `session` and the first step to show. For the full walkthrough and a demo bank web page, see [`local-test/`](local-test/README.md).

## Documentation

- [API](docs/api.md): endpoints and errors; the contract is served at `/swagger`
- [Integrations](docs/integrations.md): calling a third party from a step
- [Challenges](docs/challenge-design.md)
- [Development](docs/development.md): code layout, tests, logging, formatting
- [Decisions](docs/decisions.md), [architecture](docs/architecture.md), [open questions](docs/open-questions.md)
