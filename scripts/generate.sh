#!/bin/sh
# Regenerates matchmates-api/src/main/kotlin from openapi/openapi.yaml.
# Copy the contract from https://matchmates.ch/docs/api/v1/openapi.yaml first when it changed.
set -eu
cd "$(dirname "$0")/.."
./gradlew -q :matchmates-api:syncGeneratedApi
echo "Generated sources are in matchmates-api/src/main/kotlin."
