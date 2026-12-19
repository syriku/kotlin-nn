#!/usr/bin/env bash
# Linux/WSL AArch64 user-mode test. Always link the mock only into the test executable.
set -euo pipefail
src=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
deps="${KONAN_DATA_DIR:-$HOME/.konan}/dependencies"
cxx="${GXX_ARM:-$deps/aarch64-unknown-linux-gnu-gcc-8.3.0-glibc-2.25-kernel-4.9-2/bin/aarch64-unknown-linux-gnu-g++}"
qemu="${QEMU_ARM:-$deps/qemu-aarch64-static-5.1.0-linux-2/qemu-aarch64}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
rounds="${KNN_TEST_ROUNDS:-4}"
[[ $rounds =~ ^[1-9][0-9]*$ ]] || { echo 'KNN_TEST_ROUNDS must be a positive integer' >&2; exit 2; }
extra=("-DKNN_TEST_ROUNDS=$rounds")
sources=("$src/game.kt")
cpu=max
if [[ ${KNN_TEST_WORKER:-0} == 1 ]]; then
    echo "Checking Worker jobs and termination"
    extra+=(-DKNN_TEST_WORKER)
    sources+=("$src/worker.kt")
fi
case "${1:-}" in
    linux_arm64)
        bin="$tmp"
        "${KONANC:-${KONAN_HOME:?Set KONAN_HOME}/bin/kotlinc-native}" "${sources[@]}" \
            -target linux_arm64 -produce static -opt -o "$bin/game" \
            -Xbinary=gc=stwms -Xbinary=gcSchedulerType=manual -Xbinary=disableMmap=true
        ;;
    nx|nn)
        bin="${2:?Specify the directory containing libgame.a and game_api.h}"
        inc="${NN_SDK:?Set NN_SDK to the open-ead/nnsdk checkout}/include"
        test -f "$inc/nn/os.h" || { echo "Missing $inc/nn/os.h" >&2; exit 1; }
        if [[ $1 == nx ]]; then cpu=cortex-a57; fi
        extra+=(-DKNN_QEMU_OS -I"$inc" "$src/qemu_os.cpp")
        ;;
    *)
        echo 'Usage: bash run.sh linux_arm64 | bash run.sh <nx|nn> <archive-directory>' >&2
        exit 2
        ;;
esac
echo "Linking $1 from $bin/libgame.a as a Linux test executable"
"$cxx" -std=c++17 -O2 -fPIC -fno-exceptions -fno-rtti -funwind-tables -Wl,--gc-sections,--wrap=__cxa_throw \
    -DKNN_QEMU_MAIN -I"$bin" "$src/host.cpp" "${extra[@]}" "$bin/libgame.a" \
    -pthread -ldl -lm -o "$tmp/game-test"
timeout "${KNN_QEMU_TIMEOUT:-45s}" "$qemu" -cpu "$cpu" -L "$("$cxx" -print-sysroot)" "$tmp/game-test"
