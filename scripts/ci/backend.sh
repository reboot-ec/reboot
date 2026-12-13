#!/usr/bin/env bash
set -euo pipefail
# Credentials stay in this step, including during Compose cleanup.
if [[ -n "$POSTGRES_PORT" ]]; then
  prefix=${SERVICE^^}
  password=$(openssl rand -hex 32)
  admin=$(openssl rand -hex 32)
  jwt=$(openssl rand -hex 32)
  printf '::add-mask::%s\n' "$password" "$admin" "$jwt"
  export "${prefix}_DB_PASSWORD=$password" "${prefix}_DB_ADMIN_PASSWORD=$admin" JWT_SECRET="$jwt"
  export "${prefix}_TEST_DB_USER=${SERVICE}_user" "${prefix}_TEST_DB_PASSWORD=$password"
  export "${prefix}_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:$POSTGRES_PORT/${SERVICE}_db?sslmode=disable"
  compose=(docker compose -p "ci-$SERVICE-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
    --env-file .env.example -f infrastructure/docker/compose.yml
    -f "infrastructure/docker/compose.$SERVICE.yml")
  trap '"${compose[@]}" down --volumes --remove-orphans' EXIT
  "${compose[@]}" config --quiet
  deps=("$SERVICE-db")
  if [[ "$KAFKA" == true ]]; then
    deps+=(kafka)
    export "${prefix}_TEST_KAFKA=127.0.0.1:9092"
  fi
  "${compose[@]}" up -d --wait --wait-timeout 180 "${deps[@]}"
  if [[ "$KAFKA" == true ]]; then
    "${compose[@]}" run --rm --no-deps kafka-topics
  fi
fi

jacoco=org.jacoco:jacoco-maven-plugin:0.8.12
bash ./mvnw -B -ntp -pl "$MODULE" -am clean "$jacoco:prepare-agent" verify "$jacoco:report"
