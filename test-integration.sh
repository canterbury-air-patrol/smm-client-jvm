#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

project="smm-jvm-$(openssl rand -hex 8)"
compose=(docker compose -p "$project" -f integration/compose.yaml)
cleanup() {
    "${compose[@]}" down --volumes --timeout 3
}
trap cleanup EXIT

if ! "${compose[@]}" up --detach --wait --wait-timeout 180; then
    "${compose[@]}" logs --tail=60
    exit 1
fi

SMM_TEST_ADDRESS=$("${compose[@]}" port smm 8080)
SMM_TEST_PASSWORD=$(openssl rand -hex 24)
export SMM_TEST_ADDRESS SMM_TEST_PASSWORD
SMM_TEST_TOKEN=$("${compose[@]}" exec -T -e SMM_TEST_PASSWORD smm /code/venv/bin/python manage.py shell < integration/seed.py | tail -n 1)
[[ $SMM_TEST_TOKEN == smm_* ]] || { echo "Failed to seed the disposable asset token" >&2; exit 1; }
export SMM_TEST_TOKEN
./gradlew integrationTest "$@"
