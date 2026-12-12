#!/usr/bin/env bash
set -euo pipefail

for topic in device.registered.v1 repair.status-changed.v1 donation.completed.v1; do
  kafka-topics --bootstrap-server "$1" --create --if-not-exists \
    --topic "$topic" --partitions 1 --replication-factor 1
done
