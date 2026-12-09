#!/usr/bin/env bash
# Native unit tests that run on the build machine (no phone needed).
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
g++ -std=c++17 -Wall -Wextra -I app/src/main/cpp app/src/test/cpp/midi_parser_test.cpp -o "$out/midi_parser_test"
g++ -std=c++17 -Wall -Wextra -I app/src/main/cpp app/src/main/cpp/Mapping.cpp app/src/test/cpp/mapping_test.cpp -o "$out/mapping_test"
"$out/midi_parser_test"
"$out/mapping_test"
rm -rf "$out"
