#!/bin/sh
set -eu

log=$(mktemp)
trap 'rm -f "$log"' EXIT

# CI uses the reactor/wrapper arguments supplied by the caller. Compose uses
# the Maven image with a reactor selector or a standalone service POM.
if [ "$1" = --ci ]; then
  shift
  set -- bash ./mvnw -B -ntp -U "$@"
elif [ "$1" = --reactor ]; then
  set -- mvn -B -ntp -U -pl "$2" -am -DskipTests "${3:-package}"
else
  set -- mvn -B -ntp -U -f "$1" -DskipTests "${2:-package}"
fi

# Recheck negative resolution markers with -U without evicting valid releases.
for delay in 45 90 180 0; do
  status=0
  "$@" > "$log" 2>&1 || status=$?
  cat "$log"

  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  # A test or application can log its own HTTP failures. Require evidence
  # of an actual Maven Central transfer failure, not just an HTTP status.
  if [ "$delay" -eq 0 ] ||
     grep -Eiq 'COMPILATION ERROR|Compilation failure|There are test failures|Tests run: .*Failures: [1-9]|Tests run: .*Errors: [1-9]|Malformed POM|Non-parseable POM|checksum validation failed' "$log" ||
     ! grep -Ei '(could not transfer|transfer failed|failed to transfer|could not download).*repo\.maven\.apache\.org|repo\.maven\.apache\.org.*(transfer failed|failed to transfer)' "$log" |
       grep -Eiq 'status( code)?:? (429|502|503|504)([^0-9]|$)|Too Many Requests|timed? out|connection reset|temporary failure in name resolution|premature end of'; then
    exit "$status"
  fi

  random=$(od -An -N2 -tu2 /dev/urandom)
  delay=$((delay + random % 16))
  printf 'Transient Maven Central transfer failure. Retrying in %s seconds.\n' "$delay" >&2
  sleep "$delay"
done
