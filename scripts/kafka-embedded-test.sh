#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
for service in expense budget notification; do
  dir="services/$service-service"
  "$dir/mvnw" -f "$dir/pom.xml" -DskipTests package
done
exec services/expense-service/mvnw -f tests/kafka/pom.xml -Dtest=EmbeddedSpendingIT test
