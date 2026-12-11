#!/bin/sh
set -eu

directory=$(cd "$(dirname "$0")" && pwd)
flow_file=${1:-$directory/demo-flow.json}
container=${POSTGRES_CONTAINER:-onboarding-bff-postgres}
database=${DB_NAME:-onboarding}
username=${DB_USERNAME:-onboarding}

flow=$(cat "$flow_file")

podman exec -i "$container" psql -U "$username" -d "$database" -v ON_ERROR_STOP=1 -v flow="$flow" <<'SQL'
WITH inserted AS (
  INSERT INTO flow_definitions (document) VALUES (:'flow'::jsonb) ON CONFLICT DO NOTHING RETURNING id
)
SELECT CASE WHEN EXISTS (SELECT 1 FROM inserted) THEN 'inserted'
            ELSE 'NOT inserted: this type and version already exist, raise the version to change the flow'
       END AS result;

SELECT id, document ->> 'type' AS type, document ->> 'version' AS version
FROM flow_definitions
ORDER BY id;
SQL
