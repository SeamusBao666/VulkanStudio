#!/usr/bin/env bash
# Cross-build and verify the standalone probe or the isolated Android library.
# The script never starts native code or changes Gradle source sets.
set -euo pipefail
root=$(cd "$(dirname "$0")" && pwd)
work=$(realpath "${1:?provide the directory produced by prepare.py}")
out=$(realpath -m "${2:?provide a separate candidate output directory}")
ndk=$(realpath "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to Linux NDK r27c}")
grep -q '^Pkg.Revision = 27\.2\.12479018$' "$ndk/source.properties"
export ANDROID_NDK_HOME="$ndk" ANDROID_NDK_ROOT="$ndk"
export RUSTUP_TOOLCHAIN=1.99.1 RUSTUP_HOME="${RUSTUP_HOME:-$HOME/.rustup}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
export PATH="$bin:$PATH" CARGO_HOME="$work/cargo" CARGO_TARGET_DIR="$work/target"
export HOME="$work/home" TMPDIR="$work/tmp" GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_TERMINAL_PROMPT=0
mkdir -p "$HOME" "$TMPDIR" "$out"
rustc -V | grep '^rustc 1\.99\.1 '
source_tree=upstream
product=codex-app-server
target=(--bin "$product")
lock=7c5ca6be121cd2e6001b89aa8dcdd4d49ff589f340ac97823bbf0f8e33a8eb60
if [[ $# == 3 && ( $3 == --isolated || $3 == --review ) ]]; then
    source_tree=isolated
    product=libcodex_app_server.so
    target=(--lib)
    if [[ $3 == --review ]]; then
        # The timestamp of the pinned Codex source archive. OpenSSL's
        # mkbuildinf.pl embeds wall-clock time without SOURCE_DATE_EPOCH.
        export SOURCE_DATE_EPOCH=1797984339
        : "${CODEX_LICENSE_CACHE:?set the pinned license input directory}"
        : "${CODEX_RUNTIME_INPUTS:?set the runtime evidence directory}"
        [[ ${CODEX_RELR:-1} == 1 ]] || exit 1
        source_tree=review/isolated
        lock=9e4f624f88f09af2e7dd943b58cb96cf050b613251f4ee631afc65c0a87a708c
        export CODEX_LINK_MAP=1
    fi
elif [[ $# != 2 ]]; then
    echo 'Usage: build.sh prepared-workdir output-directory [--isolated|--review]' >&2
    exit 1
fi
cd "$work/$source_tree/codex-rust-v0.180.0/codex-rs"
echo "$lock  Cargo.lock" | sha256sum --check
if [[ $source_tree == review/isolated ]]; then
    python3 -B "$root/prepare_review.py" --check "$PWD"
fi

# Use target-qualified flags only. Host C build scripts must not inherit
# Android options. This avoids patching cc's concatenation/warning handling.
export CARGO_PROFILE_RELEASE_LTO=off CARGO_PROFILE_RELEASE_DEBUG=0 CARGO_INCREMENTAL=0
export CARGO_PROFILE_RELEASE_OPT_LEVEL=0 CARGO_PROFILE_RELEASE_CODEGEN_UNITS=32 CARGO_PROFILE_RELEASE_STRIP=symbols
for arch in x86_64 aarch64; do
    triple=$arch-linux-android
    cc=${triple}34-clang
    suffix=${triple//-/_}
    flags="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,now -C link-arg=-Wl,-z,relro"
    if [[ $arch == aarch64 ]]; then
        flags+=" -C link-arg=$("$cc" -print-libgcc-file-name)"
    fi
    export "CC_$suffix=$cc" "CXX_$suffix=$cc++" "AR_$suffix=llvm-ar"
    export "CFLAGS_$suffix=-DCURL_ENABLE_NTLM -DSQLITE_DEFAULT_AUTOVACUUM=2"
    export "BINDGEN_EXTRA_CLANG_ARGS_$suffix=--target=${triple}34 --sysroot=${bin%/bin}/sysroot"
    export "CARGO_TARGET_${suffix^^}_LINKER=$cc" "CARGO_TARGET_${suffix^^}_RUSTFLAGS=$flags"
done

for abi in x86_64 arm64-v8a; do
    triple=x86_64-linux-android
    if [[ $abi == arm64-v8a ]]; then triple=aarch64-linux-android; fi
    dest="$out/$abi"
    mkdir -p "$dest"
    # Resolve exactly the locked target graph before going offline for build.rs.
    cargo tree --locked -p codex-app-server --target "$triple" --edges normal,build \
        --prefix none --format '{p}|{l}|{r}' | sed -E 's! \(/[^)]*\)!!g; s/ \(\*\)$//' | LC_ALL=C sort -u >"$dest/dependencies.txt"
    if grep -Eq '^(v8|codex-tui|codex-code-mode-host|codex-cli|mxc-sdk) ' "$dest/dependencies.txt"; then
        echo 'Review changed dependency graph before building' >&2
        exit 1
    fi
    # Upstream code-mode-protocol/build.rs uses the locked host protoc. This
    # digest matches bin/protoc from Google's protoc-31.1-linux-x86_64.zip.
    protoc=("$CARGO_HOME"/registry/src/*/protoc-bin-vendored-linux-x86_64-3.2.0/bin/protoc)
    [[ ${#protoc[@]} == 1 ]]
    echo "caaf8517e57c57d34a7d6f0544172d9051abf58556aa35c70d3fb0d824b8cfbb  ${protoc[0]}" | sha256sum --check
    args=(--frozen --release -j "${JOBS:-6}" -p codex-app-server "${target[@]}" --target "$triple")
    if [[ $source_tree == review/isolated ]] && grep -Eq '^(debugserver-types|schemafy[^ ]*|Inflector) ' "$dest/dependencies.txt"; then
        echo 'Review DAP dependency changes' >&2
        exit 1
    fi
    if [[ $source_tree != upstream && ${CODEX_RELR:-1} == 1 ]]; then
        trace=()
        if [[ ${CODEX_LINK_MAP:-0} == 1 ]]; then
            trace=(-C "link-arg=-Wl,-Map=$dest/link.map,--why-extract=$dest/why.tsv,--no-demangle")
        fi
        cargo rustc "${args[@]}" -- "${trace[@]}" -C link-arg=-Wl,--pack-dyn-relocs=relr -C link-arg=-Wl,--icf=safe
    else
        cargo build "${args[@]}"
    fi
    artifact="$CARGO_TARGET_DIR/$triple/release/$product"
    python3 -B "$root/check_elf.py" "$abi" "$artifact" >"$dest/elf.txt"
    cp "$artifact" "$dest/$product"
    cp ../LICENSE ../NOTICE Cargo.lock "$dest/"
    if [[ $source_tree == review/isolated ]]; then
        python3 -B "$root/link_report.py" "$dest" --review
        python3 -B "$root/notices.py" "$dest" --review
    else
        python3 -B "$root/notices.py" "$dest"
    fi
    cat "$dest/elf.txt"
done
