#!/usr/bin/env bash
# Stop on errors and run from the repository root.
set -euo pipefail
cd "$(dirname "$0")/.."

# Check required tools, Compose configuration and Docker availability.
for tool in docker curl; do
  command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 1; }
done
compose=(docker compose -f compose.yml -f compose.kafka.yml)
"${compose[@]}" config --quiet
docker info >/dev/null

# Start PostgreSQL and Kafka, waiting up to 120 seconds for healthy containers.
"${compose[@]}" up -d --wait --wait-timeout 120 postgres kafka

# Create event and dead-letter topics if missing; verify three partitions and one replica.
"${compose[@]}" exec -T kafka bash -eu <<'TOPICS'
for topic in expense.registered.v1 budget.exceeded.v1; do
  for name in "$topic" "$topic.DLT"; do
    topics=/opt/kafka/bin/kafka-topics.sh
    "$topics" --bootstrap-server kafka:19092 --create --if-not-exists --topic "$name" --partitions 3 --replication-factor 1
    description=$("$topics" --bootstrap-server kafka:19092 --describe --topic "$name")
    [[ "$description" == *'PartitionCount: 3'* && "$description" == *'ReplicationFactor: 1'* ]] || {
      echo "Unexpected partition or replica count for $name" >&2; exit 1;
    }
  done
done
TOPICS

# Infrastructure-only mode leaves application startup to the IDE or another caller.
if [[ "${1:-}" == "--infra-only" ]]; then exit 0; fi

# Build the three application images and start their containers in the background.
"${compose[@]}" up -d --build expense-service budget-service notification-service

# Poll all service health endpoints within one shared timeout (180 seconds by default).
deadline=$((SECONDS + ${STARTUP_TIMEOUT_SECONDS:-180}))
for port in 8081 8082 8083; do
  until curl --fail --silent --max-time 2 "http://localhost:$port/actuator/health" >/dev/null; do
    if (( SECONDS >= deadline )); then
      echo "Service on port $port missed the readiness deadline" >&2
      "${compose[@]}" ps >&2
      exit 1
    fi
    sleep 1
  done
done
