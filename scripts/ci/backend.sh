#!/usr/bin/env bash
set -euo pipefail

: "${CATEGORY:?}"
: "${SERVICES:?}"

service_output=$(python3 -B scripts/ci/backend.py selected) || exit $?
[[ -n "$service_output" ]] || exit 1

mapfile -t service_list <<< "$service_output"

selected_names=()
for line in "${service_list[@]}"; do
  [[ -n "$line" ]] || continue
  IFS=$'\x1f' read -r s_name _ _ _ <<< "$line"
  [[ -n "$s_name" ]] && selected_names+=("$s_name")
done

echo "::notice::Selected microservices for $CATEGORY: ${selected_names[*]:-(none)}"

status=0
processed_count=0

for line in "${service_list[@]}"; do
  [[ -n "$line" ]] || continue
  IFS=$'\x1f' read -r SERVICE MODULE POSTGRES_PORT KAFKA HAS_LIBRARIES <<< "$line"
  [[ -n "$SERVICE" ]] || continue
  processed_count=$((processed_count + 1))
  echo "::group::Backend $CATEGORY - $SERVICE (Module: $MODULE)"

  # A subshell in an if condition ignores errexit, even after set -e.
  set +e
  (
    set -euo pipefail
    stage="dependency configuration"
    trap 'echo "::error::$SERVICE ($CATEGORY) failed during $stage (line $LINENO)."' ERR
    export SERVICE MODULE POSTGRES_PORT KAFKA

    if [[ "$CATEGORY" == Integration && "$SERVICE" == identity ]]; then
      POSTGRES_PORT=5432
    fi
    if [[ "$CATEGORY" == Integration && -n "$POSTGRES_PORT" ]]; then
      prefix=${SERVICE^^}
      password=$(openssl rand -hex 32)
      admin=$(openssl rand -hex 32)
      jwt=$(openssl rand -hex 32)
      printf '::add-mask::%s\n' "$password" "$admin" "$jwt"
      export "${prefix}_DB_PASSWORD=$password" "${prefix}_DB_ADMIN_PASSWORD=$admin" JWT_SECRET="$jwt"
      export "${prefix}_DB_HOST_PORT=$POSTGRES_PORT" "${prefix}_DB_NAME=${SERVICE}_db" "${prefix}_DB_USER=${SERVICE}_user"
      test_service="$SERVICE-db"
      test_port="$POSTGRES_PORT"
      test_db="${SERVICE}_db"
      test_user="${SERVICE}_user"
      test_password="$password"
      if [[ "$SERVICE" == device || "$SERVICE" == publication ]]; then
        test_service="$SERVICE-test-db"
        test_port=$([[ "$SERVICE" == device ]] && echo 15434 || echo 15435)
        test_db="${SERVICE}_test_db"
        test_user="${SERVICE}_test_user"
        test_password=$(openssl rand -hex 32)
        printf '::add-mask::%s\n' "$test_password"
        export "${prefix}_TEST_DB_NAME=$test_db" "${prefix}_TEST_DB_HOST_PORT=$test_port"
        export "${prefix}_TEST_DB_USER=$test_user" "${prefix}_TEST_DB_PASSWORD=$test_password"
        if [[ "$SERVICE" == device ]]; then
          export DEVICE_TEST_DB_ADMIN_USER=device_test_admin DEVICE_TEST_DB_ADMIN_PASSWORD="$admin"
          printf '::add-mask::%s\n' "$admin"
        fi
      else
        export "${prefix}_TEST_DB_USER=$test_user" "${prefix}_TEST_DB_PASSWORD=$test_password"
      fi
      export "${prefix}_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:$test_port/$test_db?sslmode=disable"
      export REBOOT_RESOURCE_PREFIX="ci-$SERVICE-${CATEGORY,,}-${GITHUB_RUN_ID:?}-${GITHUB_RUN_ATTEMPT:?}"
      compose=(docker compose -p "$REBOOT_RESOURCE_PREFIX"
        --env-file .env.example -f infrastructure/docker/compose.yml)
      if [[ "$SERVICE" == identity ]]; then
        # The internal-only bridge prevents host port forwarding. Override it only in CI.
        override="$RUNNER_TEMP/$REBOOT_RESOURCE_PREFIX.yml"
        cat > "$override" <<EOF
services:
  identity-db:
    ports: ["127.0.0.1:$POSTGRES_PORT:5432"]
networks:
  identity-network:
    internal: false
EOF
        compose+=(-f "$override")
      else
        if [[ "$SERVICE" == device || "$SERVICE" == publication ]]; then
          compose+=(-f "infrastructure/docker/compose.$SERVICE-test.yml")
        else
          compose+=(-f "infrastructure/docker/compose.$SERVICE.yml")
        fi
      fi

      "${compose[@]}" config --quiet
      cleanup_docker() {
        local result=$?
        trap - ERR
        "${compose[@]}" down --volumes < /dev/null || {
          echo "::error::Compose cleanup failed for $SERVICE."
          exit 1
        }
        exit "$result"
      }

      deps=("$test_service")
      if [[ "$KAFKA" == true ]]; then
        deps+=(kafka)
        export "${prefix}_TEST_KAFKA=127.0.0.1:9092"
      fi
      stage="dependency startup and container health checks"
      echo "Starting ${deps[*]} for $SERVICE"
      trap cleanup_docker EXIT
      "${compose[@]}" up -d --wait --wait-timeout 180 "${deps[@]}" < /dev/null

      stage="PostgreSQL host readiness on 127.0.0.1:$test_port"
      echo "Checking $stage as $test_user"
      command -v psql >/dev/null
      deadline=$((SECONDS + 60))
      until PGPASSWORD="$test_password" PGCONNECT_TIMEOUT=3 PGSSLMODE=disable \
          timeout 5s psql -X -w -h 127.0.0.1 -p "$test_port" -U "$test_user" \
          -d "$test_db" -c 'SELECT 1' >/dev/null 2>&1; do
        if (( SECONDS >= deadline )); then
          echo "::error::$SERVICE failed $stage (application login/query timed out)."
          exit 1
        fi
        sleep 1
      done

      if [[ "$KAFKA" == true ]]; then
        stage="Kafka topic initialization"
        echo "Checking $stage for $SERVICE"
        timeout 180s "${compose[@]}" run --rm --no-deps -T kafka-topics < /dev/null
        stage="Kafka host readiness and topic verification"
        timeout 30s bash -c 'until (echo > /dev/tcp/127.0.0.1/9092) 2>/dev/null; do sleep 1; done'
        topics=$(timeout 30s "${compose[@]}" exec -T kafka kafka-topics --bootstrap-server kafka:29092 --list)
        required=(device.registered.v1)
        if [[ "$SERVICE" == repair ]]; then
          "${compose[@]}" exec -T kafka kafka-topics --bootstrap-server kafka:29092 --create --if-not-exists \
            --topic repair.status-changed.v1 --partitions 1 --replication-factor 1
          topics=$(timeout 30s "${compose[@]}" exec -T kafka kafka-topics --bootstrap-server kafka:29092 --list)
          required+=(repair.status-changed.v1)
        fi
        mapfile -t extra < infrastructure/terraform/modules/kafka/extra-topics.txt
        required+=("${extra[@]}")
        for topic in "${required[@]}"; do
          if ! grep -Fxq "$topic" <<< "$topics"; then
            echo "::error::$SERVICE missing Kafka topic $topic."
            exit 1
          fi
        done
      fi
      echo "Dependencies ready for $SERVICE"
    fi

    case "$CATEGORY" in
      Unit) goals=(test '-Dtest=*Test,*Tests,!*IntegrationTest,!*ControllerSecurityTest') ;;
      Functional)
        case "$SERVICE" in
          identity|organization) goals=(test '-Dtest=*IntegrationTest' -Dgroups=functional) ;;
          *) goals=(test '-Dtest=*ControllerSecurityTest') ;;
        esac ;;
      Integration)
        if [[ -n "$POSTGRES_PORT" && "$SERVICE" != identity ]]; then
          goals=(test-compile failsafe:integration-test failsafe:verify)
        else
          goals=(test '-Dtest=*IntegrationTest' -DexcludedGroups=functional)
        fi ;;
      *) exit 1 ;;
    esac

    stage="Maven"
    mvn_result=0
    # Upstream libraries have unit tests only. Require service evidence in every category below.
    strict=true
    if [[ "$CATEGORY" != Unit && "$HAS_LIBRARIES" == true ]]; then
      strict=false
    fi
    if sh scripts/maven-package.sh --ci -pl "$MODULE" -am clean "${goals[@]}" \
      -DfailIfNoTests="$strict" -Dsurefire.failIfNoSpecifiedTests="$strict" < /dev/null; then
      :
    else
      mvn_result=$?
      echo "::error::Maven $CATEGORY tests failed for $SERVICE (exit code $mvn_result)."
    fi

    stage="report collection and validation"
    report_result=0
    python3 -B scripts/ci/backend.py test-reports "$MODULE/target" "backend-evidence/$SERVICE/target" || {
      report_result=$?
      echo "::error::JUnit/Failsafe $stage failed for $SERVICE ($CATEGORY)."
    }
    if [[ "$CATEGORY" == Unit ]]; then
      python3 -B scripts/ci/backend.py library-reports "$MODULE" || report_result=$?
    fi
    if (( mvn_result != 0 )); then
      exit "$mvn_result"
    fi
    exit "$report_result"
  )
  service_result=$?
  set -e

  if [[ "$service_result" -eq 0 ]]; then
    echo "::notice::Backend $CATEGORY passed for $SERVICE."
  else
    echo "::error::Backend $CATEGORY failed for $SERVICE (exit code $service_result)."
    status=1
  fi
  echo "::endgroup::"
done

echo "::notice::Backend $CATEGORY summary: processed $processed_count service(s). Final exit code: $status"
exit "$status"
