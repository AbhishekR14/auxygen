#!/usr/bin/env bash
# Play a scripted mix on a virtual Inpulse 200 MK2 (no controller or phone needed).
# 1. Exports the starter map as the app sees it (Kotlin: ControllerMapping.toFlat, EngineActions.table).
# 2. Builds app/src/test/cpp/virtual_inpulse.cpp with the real parser, mapping and DJ engine (g++).
# 3. Sends raw MK2 MIDI through them, checks each step and writes master.wav / headphones.wav.
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/build/virtual-inpulse
mkdir -p "$out"
./gradlew -q testDebugUnitTest --tests 'com.auxygen.dj.engine.VirtualInpulseExportTest' --rerun
CPP=app/src/main/cpp
ST=$CPP/third_party/soundtouch
obj=$(mktemp -d)
trap 'rm -rf "$obj"' EXIT
for f in $ST/source/*.cpp; do
  g++ -std=c++17 -O2 -w -I $ST/include -DST_NO_EXCEPTION_HANDLING=1 -DSOUNDTOUCH_DISABLE_X86_OPTIMIZATIONS=1 -c "$f" -o "$obj/st_$(basename "$f" .cpp).o" &
done
wait
g++ -std=c++17 -O2 -Wall -Wextra -I $CPP -I $ST/include -DST_NO_EXCEPTION_HANDLING=1 -DSOUNDTOUCH_DISABLE_X86_OPTIMIZATIONS=1 \
  $CPP/Deck.cpp $CPP/EngineCore.cpp $CPP/Resampler.cpp $CPP/Mapping.cpp app/src/test/cpp/virtual_inpulse.cpp "$obj"/st_*.o \
  -o "$obj/virtual_inpulse"
"$obj/virtual_inpulse" "$out/starter-tables.txt" "$out"
