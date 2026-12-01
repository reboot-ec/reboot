#!/bin/sh
set -eu

log=$(mktemp)
trap 'rm -f "$log"' EXIT

# A fresh Maven invocation with -U rechecks downloads that failed on the previous attempt.
for delay in 45 90 180 0; do
  status=0
  mvn -B -ntp -U -f "$1" -DskipTests package > "$log" 2>&1 || status=$?
  cat "$log"

  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if [ "$delay" -eq 0 ] || ! grep -Eq 'status code: 429|Too Many Requests \(429\)' "$log"; then
    exit "$status"
  fi

  printf 'Maven received HTTP 429. Retrying in %s seconds.\n' "$delay" >&2
  sleep "$delay"
done
