# Local end-to-end test

Runs a two-step onboarding: first name, last name, completed. Run the commands from the project root.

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

## Demo bank web page

A demo bank: sign up with your address and email, then a fake account page. The current flow has no challenge; flows with reCAPTCHA need its three settings in `.env`, and a site key that allows `localhost`. Restart `quarkusDev` after dependencies change.

```sh
./local-test/insert-flow.sh local-test/signup-flow.json
./local-test/web-server.py      # open http://localhost:3000
```

Click **Sign up**. The account page shows what the browser collected; the engine does not return it. Log in is not part of the demo. The calls are listed under the page. `WEB_PORT` and `ENGINE_URL` change the defaults. After inserting a new flow version, restart the service or wait 10 minutes.

The demo flow ends with a call to a third party (an integration on the last step): `podman compose up -d` also starts a WireMock container, `bank-integrations`, on port 9091 (`INTEGRATIONS_PORT`), whose stub is in `local-test/wiremock/mappings`. The engine sends the onboarding id, and what the third party returns becomes the final step's `link` and access code. The account page shows the access code.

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
