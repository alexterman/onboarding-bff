# Local end-to-end test

Runs a two-step onboarding: first name, last name, completed. The flow begins with a `START` step, which completes during the start request. Run the commands from the project root.

## 1. Start the service

```sh
cp .env.example .env         # once
podman machine start         # after each reboot
podman compose up -d
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
./gradlew quarkusDev         # http://localhost:8099
```

## 2. Add the flow

In a second terminal, once the service is running:

```sh
./local-test/insert-flow.sh
```

It adds `demo-flow.json` (type `DEMO`). Running it again changes nothing.

## 3. Run the requests

In Postman, run the requests of the `Onboarding BFF - DEMO flow` collection in order. The session JWT is saved automatically.

| Request | Expected `nextStep` |
|---|---|
| 1. Start onboarding | `first-name` |
| 2. Submit first name | `last-name` |
| 3. Submit last name | `onboarding-completed`, with `Welcome!` |
| 4. Get next step | `onboarding-completed` |

## Web page with real reCAPTCHA

A form (first and last name) with reCAPTCHA both at start and on submit. It needs the three reCAPTCHA settings in `.env`, and the site key must allow `localhost`. Restart `quarkusDev` after dependencies change.

```sh
./local-test/insert-flow.sh local-test/signup-flow.json
./local-test/web-server.py      # open http://localhost:3000
```

Opening the page passes the start challenge before the form appears; submitting passes the second one. The calls are listed under the form. `WEB_PORT` and `ENGINE_URL` change the defaults.

## Check the database

```sh
podman exec onboarding-bff-postgres psql -U onboarding -d onboarding \
  -c 'SELECT id, flow_type, flow_version, status FROM onboardings' \
  -c 'SELECT onboarding_id, step_id, input, status FROM step_submissions ORDER BY id'
```

## Change the flow

Edit `demo-flow.json`, **raise `version`**, and run `insert-flow.sh` again. New onboardings use it after a restart or within 10 minutes.

## Start from an empty database

```sh
podman compose down -v       # deletes all local data
```

Then start again from step 1.
