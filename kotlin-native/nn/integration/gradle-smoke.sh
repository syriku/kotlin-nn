#!/usr/bin/env bash
# Run after installKonan and the GNU-header setup described in ../README.md.
set -euo pipefail
: "${NN_SDK:?Set NN_SDK to the open-ead/nnsdk checkout}"
: "${KNN_LLVM_HOME:?Set KNN_LLVM_HOME to the Kotlin/Native LLVM 21 toolchain}"
: "${KNN_GNU_HEADERS:?Set KNN_GNU_HEADERS to the AArch64 GNU cross-header root}"
test -z "${KNN_SYSROOT:-}" || { echo 'Unset KNN_SYSROOT for this GNU-only test.' >&2; exit 2; }
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
root=$(cd "$here/../../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
game="$work/Game Sample"
repo="$work/repository"
# Use both forms of plugin resolution on the same generated project.
"$root/gradlew" -p "$root/kotlin-native/nn" "$@" newGame "-PgameDir=$game" publish "-PnnPublishDir=$repo"
grep -Fxq 'nn.local.properties' "$game/.gitignore"
build() { "$game/gradlew" -p "$game" "$@"; }
# A separate dependency must supply the matching platform KLIB and stay out of the C API.
echo 'include(":logic")' >> "$game/settings.gradle.kts"
mkdir -p "$game/logic/src/commonMain/kotlin"
cat > "$game/logic/build.gradle.kts" <<'KTS'
plugins { id("io.github.syriku.kotlin-nn") }
kotlinNn { baseName.set("logic") }
KTS
cat >> "$game/build.gradle.kts" <<'KTS'
dependencies {
    add("nxKlibs", project(":logic"))
    add("nnKlibs", project(":logic"))
}
KTS
echo -e 'package logic\nfun increment(i: Int) = i + 1' > "$game/logic/src/commonMain/kotlin/Logic.kt"
sed -i 's/fun tick(input: Int): Int = input + 1/fun tick(input: Int): Int = logic.increment(input)/' "$game/src/commonMain/kotlin/game.kt"
build "$@" :nxStatic :nnStatic
export KNN_TEST_WORKER=1
for target in nx nn; do
    dest="$game/build/kotlinNn/$target/static"
    grep -Fq '(*tick)' "$dest/game_api.h"
    if grep -Fq '(*increment)' "$dest/game_api.h"; then exit 1; fi
    bash "$here/run.sh" "$target" "$dest"
done
# No checkout path remains when loading the Maven publication.
mv "$game/nn.local.properties" "$work/local"
build "$@" "-PnnRepository=$repo" clean check :nnRuntimeProbe :nxRuntimeProbe
# Keep a version mismatch from silently loading the checkout.
mv "$work/local" "$game/nn.local.properties"
if build "$@" -PkotlinNnVersion=0.0-invalid help >"$work/mismatch.log" 2>&1; then
    echo 'Expected checkout version mismatch' >&2
    exit 1
fi
grep -q 'Requested Kotlin/nn 0.0-invalid' "$work/mismatch.log"
echo "Console plugin and host checks passed"
