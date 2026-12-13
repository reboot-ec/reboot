#!/usr/bin/env bash
set -uo pipefail

: "${CATEGORY:?}"
: "${SERVICES:?}"

service_list=$(python3 -B scripts/ci/backend.py selected) || exit $?
[[ -n "$service_list" ]] || exit 1

status=0
while IFS=$'\t' read -r SERVICE MODULE POSTGRES_PORT KAFKA; do
  [[ -n "$SERVICE" ]] || continue
  echo "::group::Backend $CATEGORY - $SERVICE"
  if (
    set -euo pipefail
    export SERVICE MODULE POSTGRES_PORT KAFKA

    if [[ "$CATEGORY" == Integration && -n "$POSTGRES_PORT" ]]; then
      prefix=${SERVICE^^}
      password=$(openssl rand -hex 32)
      admin=$(openssl rand -hex 32)
      jwt=$(openssl rand -hex 32)
      printf '::add-mask::%s\n' "$password" "$admin" "$jwt"
      export "${prefix}_DB_PASSWORD=$password" "${prefix}_DB_ADMIN_PASSWORD=$admin" JWT_SECRET="$jwt"
      export "${prefix}_TEST_DB_USER=${SERVICE}_user" "${prefix}_TEST_DB_PASSWORD=$password"
      export "${prefix}_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:$POSTGRES_PORT/${SERVICE}_db?sslmode=disable"
      compose=(docker compose -p "ci-$SERVICE-${CATEGORY,,}-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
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

    result=0
    if bash ./mvnw -B -ntp -f "$MODULE/pom.xml" clean "$jacoco:prepare-agent" "${goals[@]}" \
      -DfailIfNoTests=true -Dsurefire.failIfNoSpecifiedTests=true \
      "-Djacoco.destFile=$PWD/$MODULE/target/$CATEGORY.exec"; then
      :
    else
      result=$?
    fi
    if [[ -s "$MODULE/target/$CATEGORY.exec" ]]; then
      if ! bash ./mvnw -B -ntp -f "$MODULE/pom.xml" "$jacoco:report" \
        "-Djacoco.dataFile=$PWD/$MODULE/target/$CATEGORY.exec" \
        "-Djacoco.outputDirectory=$PWD/$MODULE/target/site/jacoco/$CATEGORY"; then
        result=1
      fi
    else
      result=1
    fi

    evidence="backend-evidence/$SERVICE/target"
    mkdir -p "$evidence"
    if [[ "$CATEGORY" == Functional ]]; then
      while IFS= read -r -d '' report; do
        mv "$report" "${report%/*}/TEST-functional-${report##*/TEST-}"
      done < <(find "$MODULE/target" -path '*/surefire-reports/TEST-*.xml' -print0)
    fi
    if ! python3 - "$MODULE/target" <<'PY'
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
    then
      result=1
    fi

    python3 - "$MODULE/target" <<'PY'
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

for path in Path(sys.argv[1]).glob("*-reports/TEST-*.xml"):
    tree = ET.parse(path)
    for elem in tree.iter():
        for child in list(elem):
            if child.tag in ("properties", "system-err", "system-out"):
                elem.remove(child)
            elif child.tag in ("error", "failure"):
                child.attrib.pop("message", None)
                child.text = None
    tree.write(path, encoding="utf-8", xml_declaration=True)
PY
    for report_dir in surefire-reports failsafe-reports; do
      if [[ -d "$MODULE/target/$report_dir" ]]; then
        cp -a "$MODULE/target/$report_dir" "$evidence/"
      fi
    done
    if [[ -s "$MODULE/target/$CATEGORY.exec" ]]; then
      cp "$MODULE/target/$CATEGORY.exec" "$evidence/"
    fi
    if [[ -s "$MODULE/target/site/jacoco/$CATEGORY/jacoco.xml" ]]; then
      mkdir -p "$evidence/site/jacoco"
      cp -a "$MODULE/target/site/jacoco/$CATEGORY" "$evidence/site/jacoco/"
    else
      result=1
    fi
    exit "$result"
  ); then
    echo "::notice::Backend $CATEGORY passed for $SERVICE."
  else
    echo "::error::Backend $CATEGORY failed for $SERVICE."
    status=1
  fi
  echo "::endgroup::"
done <<< "$service_list"

exit "$status"
