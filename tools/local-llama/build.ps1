# Run from PowerShell on Windows. Only the official, checksum-pinned source
# archive is fetched, and only when absent. The model is never part of this build.
[CmdletBinding()]
param(
    [string] $Sdk = $env:ANDROID_HOME,
    [string] $Root = (Join-Path $PSScriptRoot '..\..\..'),
    [ValidateRange(1,3)][int] $Jobs = 3,
    [switch] $BackendOnly
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-CommandSucceeded([string] $Operation) {
    if ($LASTEXITCODE -ne 0) { throw "$Operation failed (exit $LASTEXITCODE)" }
}

$Root = [System.IO.Path]::GetFullPath($Root)
$ndk = Join-Path $Sdk 'ndk\27.2.12479018'
$bin = Join-Path $Sdk 'cmake\3.22.1\bin'
$cmake = Join-Path $bin 'cmake.exe'
$llvm = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$work = Join-Path $Root 'llama'
$build = Join-Path $work 'build'
$out = Join-Path $Root 'jniLibs\arm64-v8a'
$commit = '7b923e60af99239b876f33c192b736623ab573cf'
$sha256 = 'F9DE435F3B356D0BE32198A3DB551C100DCF2F6A4C85AFB9C0F69A986A422FC0'
$archive = Join-Path $work 'llama-v1.2.0.tar.gz'
$src = Join-Path $work "llama.cpp-$commit"

if (!(Test-Path -LiteralPath $cmake) -or !(Test-Path -LiteralPath $llvm)) {
    throw 'Install Android SDK CMake 3.22.1 and NDK 27.2.12479018 first'
}
[void][System.IO.Directory]::CreateDirectory($work)
if (!(Test-Path -LiteralPath $archive)) {
    & curl.exe --fail --location --proto '=https' --proto-redir '=https' --retry 2 --max-time 300 `
        --output "$archive.part" "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/$commit"
    Assert-CommandSucceeded 'Download'
    if ((Get-FileHash -LiteralPath "$archive.part" -Algorithm SHA256).Hash -ne $sha256) {
        throw 'Archive checksum mismatch'
    }
    Move-Item -LiteralPath "$archive.part" -Destination $archive
}
if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $sha256) {
    throw 'Cached archive checksum mismatch'
}
& tar.exe -xzf $archive -C $work
Assert-CommandSucceeded 'Source extraction'

& $cmake -S $PSScriptRoot -B $build -G Ninja "-DCMAKE_MAKE_PROGRAM=$bin\ninja.exe" `
    "-DCMAKE_TOOLCHAIN_FILE=$ndk\build\cmake\android.toolchain.cmake" `
    '-DANDROID_ABI=arm64-v8a' '-DANDROID_PLATFORM=android-28' '-DANDROID_STL=c++_static' `
    '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON' '-DCMAKE_BUILD_TYPE=Release' `
    "-DLLAMA_BUILD_COMMIT=$commit" "-DVICO_LLAMA_SRC=$($src.Replace('\','/'))"
Assert-CommandSucceeded 'CMake configure'
if ($BackendOnly) {
    & $cmake --build $build --target server-context --parallel $Jobs
    Assert-CommandSucceeded 'Compile llama.cpp'
    return
}
& $cmake --build $build --target vicollm --parallel $Jobs
Assert-CommandSucceeded 'Compile and link'

# Require all pinned hook sites to have survived static linking and section GC.
$linked = & "$llvm\llvm-nm.exe" --defined-only (Join-Path $build 'libvicollm.so')
Assert-CommandSucceeded 'Read linked hooks'
foreach ($hook in 'llama_model_load_from_file','llama_process','_Z21common_sampler_acceptP14common_samplerib') {
    $hit = @($linked | Where-Object { $_ -match " __wrap_$hook$" })
    if ($hit.Count -ne 1) { throw "Missing or ambiguous llama.cpp hook: $hook" }
    $hit
}

$lib = Join-Path $work 'libvicollm.so'
& "$llvm\llvm-strip.exe" --strip-unneeded -o $lib (Join-Path $build 'libvicollm.so')
Assert-CommandSucceeded 'Strip'
$elf = & "$llvm\llvm-readelf.exe" -hlWd $lib
Assert-CommandSucceeded 'Read ELF'
$segments = @($elf | Where-Object { $_ -match '^\s*LOAD\s' })
if (!($elf -match 'Machine:\s+AArch64') -or !$segments.Count -or
    ($segments | Where-Object { $_ -notmatch '\s0x4000\s*$' })) {
    throw 'Expected AArch64 ELF with 16 KiB LOAD segment alignment'
}
$symbols = & "$llvm\llvm-nm.exe" -D --defined-only $lib
Assert-CommandSucceeded 'Read dynamic symbols'
foreach ($method in 'Open','Load','Phase','Complete','Cancel','Close') {
    if (!($symbols -match " Java_dev_vklab_lab_LocalLlama_native$method$")) {
        throw "Missing JNI method native$method"
    }
}
$deps = @($elf | Where-Object { $_ -match '\(NEEDED\)' })
if ($deps | Where-Object { $_ -notmatch '\[lib(c|m|dl|log|android)\.so\]' }) {
    throw "Unexpected dynamic dependency $deps"
}
$segments
$deps
$symbols | Select-String 'Java_dev_vklab_lab_LocalLlama_'
[void][System.IO.Directory]::CreateDirectory($out)
Copy-Item -LiteralPath $lib -Destination (Join-Path $out 'libvicollm.so') -Force
Get-FileHash -LiteralPath (Join-Path $out 'libvicollm.so') -Algorithm SHA256 | Format-List
