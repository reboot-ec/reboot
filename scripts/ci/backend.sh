#!/usr/bin/env bash
set -euo pipefail
# Credentials stay in this step, including during Compose cleanup.
if [[ "$CATEGORY" == Integration && -n "$POSTGRES_PORT" ]]; then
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
# Run only the selected engine and suite. Package once after gathering evidence.
case "$CATEGORY" in
  Unit) goals=(test '-Dtest=*Test,*Tests,!*IntegrationTest,!*ControllerSecurityTest') ;;
  Functional)
    case "$SERVICE" in
      identity|organization) goals=(test '-Dtest=*IntegrationTest' -Dgroups=functional) ;;
      *) goals=(test '-Dtest=*ControllerSecurityTest') ;;
    esac ;;
  Integration)
    if [[ -n "$POSTGRES_PORT" ]]; then
      goals=(test-compile failsafe:integration-test failsafe:verify)
    else
      goals=(test '-Dtest=*IntegrationTest' -DexcludedGroups=functional)
    fi ;;
  *) exit 1 ;;
esac
bash ./mvnw -B -ntp -f "$MODULE/pom.xml" clean "$jacoco:prepare-agent" "${goals[@]}" \
  -DfailIfNoTests=true -Dsurefire.failIfNoSpecifiedTests=true \
  "-Djacoco.destFile=$PWD/$MODULE/target/$CATEGORY.exec"
test -s "$MODULE/target/$CATEGORY.exec"

# Each matrix entry must have its own evidence before reports are merged.
python3 - "$MODULE/target" <<'PY'
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

reports = list(Path(sys.argv[1]).glob("*-reports/TEST-*.xml"))
if not reports:
    raise SystemExit("Missing Maven test reports")
for report in reports:
    suite = ET.parse(report).getroot()
    if int(suite.attrib["tests"]) <= 0 or any(
        int(suite.attrib[key]) for key in ("errors", "failures", "skipped")
    ):
        raise SystemExit(f"Incomplete test suite: {report}")
PY
