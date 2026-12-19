#!/usr/bin/env bash
# Native unit tests that run on the build machine (no phone needed).
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
CPP=app/src/main/cpp
ST=$CPP/third_party/soundtouch
FLAGS="-std=c++17 -O2 -Wall -Wextra -I $CPP -I $ST/include -DST_NO_EXCEPTION_HANDLING=1 -DSOUNDTOUCH_DISABLE_X86_OPTIMIZATIONS=1"
g++ $FLAGS app/src/test/cpp/midi_parser_test.cpp -o "$out/midi_parser_test"
g++ $FLAGS $CPP/Mapping.cpp app/src/test/cpp/mapping_test.cpp -o "$out/mapping_test"
# SoundTouch once as objects (no warnings from third-party code)
for f in $ST/source/*.cpp; do
  g++ -std=c++17 -O2 -w -I $ST/include -DST_NO_EXCEPTION_HANDLING=1 -DSOUNDTOUCH_DISABLE_X86_OPTIMIZATIONS=1 -c "$f" -o "$out/st_$(basename "$f" .cpp).o" &
done
wait
g++ $FLAGS $CPP/Deck.cpp $CPP/EngineCore.cpp $CPP/Resampler.cpp app/src/test/cpp/engine_test.cpp "$out"/st_*.o -o "$out/engine_test"
g++ $FLAGS $CPP/Resampler.cpp app/src/test/cpp/resampler_test.cpp -o "$out/resampler_test"
"$out/midi_parser_test"
"$out/mapping_test"
"$out/engine_test"
"$out/resampler_test"
