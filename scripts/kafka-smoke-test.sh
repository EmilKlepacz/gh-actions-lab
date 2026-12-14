#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if services/expense-service/mvnw -f tests/kafka/pom.xml -Dtest=RunningStackSmokeIT test; then
  exit 0
else
  status=$?
  if command -v docker >/dev/null; then
    docker compose -f compose.yml -f compose.kafka.yml ps --format 'table {{.Name}}\t{{.Status}}' >&2 || true
  fi
  exit "$status"
fi
