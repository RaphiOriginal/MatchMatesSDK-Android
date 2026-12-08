#!/bin/sh
# Downloads the shared contract fixtures (`externalValue` in openapi.yaml) from matchmates.ch.
# MatchMates tests against the same files, so a field change turns a test red on both sides.
set -eu
cd "$(dirname "$0")/.."
base="https://matchmates.ch/docs/api/v1/fixtures"
dest="matchmates-sdk/src/test/resources/fixtures"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

names=$(grep -o 'externalValue: fixtures/[a-z0-9-]*\.json' openapi/openapi.yaml | sed 's|.*fixtures/||' | sort -u)
for name in $names; do
    curl --fail --silent --show-error --proto '=https' --max-time 30 -o "$tmp/$name" "$base/$name"
    python3 -I -c 'import json, sys; json.load(open(sys.argv[1]))' "$tmp/$name"
done
mkdir -p "$dest"
cp "$tmp"/*.json "$dest/"
echo "$(echo "$names" | wc -l | tr -d ' ') fixtures in $dest"
