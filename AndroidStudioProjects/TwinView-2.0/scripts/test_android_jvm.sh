#!/usr/bin/env bash
# Compiles and runs the pure-JVM Android unit tests (domain layer, DTOs, mappers, error mapping)
# WITHOUT the Android SDK, using the Kotlin compiler, Gson and JUnit jars bundled with a Gradle 8.x
# distribution. Android Studio's `gradlew testDebugUnitTest` runs the same tests on a full build.
#   GRADLE_LIB=/path/to/gradle-8.x/lib scripts/test_android_jvm.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
G="${GRADLE_LIB:-$(ls -d /opt/gradle-8*/lib 2>/dev/null | head -1)}"
jar() { ls "$G"/$1 2>/dev/null | head -1; }
KOTLIN_STDLIB=$(jar 'kotlin-stdlib-2*.jar'); COROUTINES=$(jar 'kotlinx-coroutines-core-jvm-*.jar')
GSON=$(jar 'gson-2*.jar'); JUNIT=$(jar 'junit-4*.jar'); HAMCREST=$(jar 'hamcrest-core-*.jar')
CP="$KOTLIN_STDLIB:$COROUTINES:$GSON:$JUNIT:$HAMCREST"
COMPILER_CP=$(ls "$G"/kotlin-compiler-embeddable-*.jar "$G"/kotlin-stdlib-2*.jar "$G"/kotlin-script-runtime-*.jar \
  "$G"/kotlin-reflect-*.jar "$G"/kotlin-daemon-embeddable-*.jar "$G"/trove4j-*.jar "$G"/annotations-*.jar "$COROUTINES" | tr '\n' ':')
SRC="$ROOT/android/app/src/main/java/com/twinview/app"
TEST="$ROOT/android/app/src/test/java/com/twinview/app"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
FILES=$(find "$SRC/domain" "$SRC/data/remote/dto" "$SRC/data/mapper" -name '*.kt'; echo "$SRC/data/remote/ErrorMapper.kt"; find "$SRC/core/sync" "$SRC/imaging/core" -name '*.kt'; find "$TEST/domain" "$TEST/data" "$TEST/core" "$TEST/imaging" -name '*.kt')
java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -nowarn \
  -cp "$CP" -d "$OUT" $FILES
cd "$ROOT/android/app"
java -cp "$OUT:$CP" org.junit.runner.JUnitCore \
  com.twinview.app.domain.ValidationTest com.twinview.app.domain.UseCaseTest com.twinview.app.data.MappersAndErrorsTest com.twinview.app.core.RefreshGateTest \
  com.twinview.app.imaging.PipelineConfigTest com.twinview.app.imaging.ImageValidationTest \
  com.twinview.app.imaging.QualityEvaluatorTest com.twinview.app.imaging.GeometryTest com.twinview.app.imaging.CaptureRecordJsonTest com.twinview.app.imaging.NameplateParserTest com.twinview.app.imaging.NameplateReviewLogicTest
