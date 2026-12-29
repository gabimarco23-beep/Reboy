#!/usr/bin/env bash
# Compile FrameTimeline.kt avec son test et le lance (kotlinc dans le PATH, ou KOTLINC=...).
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
${KOTLINC:-kotlinc} app/src/main/java/com/reboy/ui/game/FrameTimeline.kt scripts/fluidity-test/TimelineTest.kt -include-runtime -d "$OUT/test.jar"
java -cp "$OUT/test.jar" TimelineTestKt
