# Contributing to VicoFun

Thanks for considering a contribution. Please keep changes focused and report exactly what was verified.

## Licensing

Submit only work you have the right to contribute. Unless you explicitly
state otherwise, contributions intentionally submitted for inclusion in
VicoFun are covered by Section 5 of the [Apache License 2.0](LICENSE).
Identify third-party materials, their sources and redistribution terms.
Keep copyright and license notices intact and mark changes to upstream files.
Do not include employer-owned work without permission.

## Before changing code

1. Read [AGENTS.md](AGENTS.md) for the project boundaries and architecture principles.
2. Check whether a change belongs to the editor, the native SDK/toolchain, an editable example, or the AI integration. New host capabilities belong in reusable native APIs, not hidden special cases for a sample.
3. Do not include tokens, API keys, signing keys, keystores, `local.properties`, or personal device data in an issue, commit or pull request.
4. Use your personal GitHub account for this repository. Set a repository-local identity if your machine has multiple accounts:

   ```sh
   git config --local user.name "Your Name"
   git config --local user.email "<id>+<username>@users.noreply.github.com"
   git config --local credential.https://github.com.username "<username>"
   git var GIT_AUTHOR_IDENT
   git var GIT_COMMITTER_IDENT
   ```

## Build and checks

JDK 17, Python 3.13, Android SDK Platforms 36 and 37.0, Build Tools 35.0.0 and 36.0.0, NDK 27.2.12479018 and CMake 3.22.1 are required. Set `JAVA_HOME` and `ANDROID_HOME`. On Windows use `gradlew.bat`; on Linux and macOS use `./gradlew`.

Install `platforms;android-37.0` for the ADK Android AAR. Install `build-tools;35.0.0` before the first Gradle invocation so AGP 8.13 can resolve that platform. Package checks also require `build-tools;36.0.0`. The editor targets 36. Standalone projects and JVM test stubs still use SDK 36.

[ADK is the default Agent driver](docs/AGENT-DRIVERS.md). An old Koog selection migrates to ADK without changing accounts, mode or saved conversations. ADK and tool-free Chat use the existing OpenAI, DeepSeek, Claude, Gemini and GLM API connections. See [provider compatibility](docs/PROVIDER-COMPATIBILITY.md). Default direct builds retain the JNI baseline. The separate personal CLI candidate connects to a matching signed VicoFun Runtime package. [Full build prerequisites and verification](docs/BUILD-THREE-DRIVERS.md) cover Linux x86_64 and WSL2. Use `-PstudioLite` for the ADK-only variant, including on macOS without a verified cache. Plan sign-in is disabled in ordinary builds and reserved for separately eligible personal tests. See [LICENSE](LICENSE) before sharing a build.

Wireless ADB pairing and external app control are retired. Current VicoFun builds exclude those drivers and require no local ADB dependency cache. The [legacy notices](licenses/local-adb/NOTICE.md) remain for earlier versions. Desktop MCP connections and the [in-app browser](docs/DEVICE-CONTROL.md) have separate transports. See [VicoFun feature coverage](docs/CONTROL-COVERAGE.md) for the isolated emulator checks.

The toolchain archives are pinned in [prebuilt/toolchain-debs](prebuilt/toolchain-debs) and covered by `native/Experiment/toolchain/lock-*.json`. Gradle prepares missing files. You can also rebuild the host inputs offline from the repository using the following commands.

```sh
python -B native/Experiment/toolchain/download.py x86_64 aarch64
python -B native/Experiment/toolchain/extract.py x86_64
python -B native/Experiment/toolchain/extract.py aarch64
python -B native/Experiment/toolchain/pack.py
```

Then run:

```sh
python -B tools/native_lessons.py --check
python -B tools/verify_spatial.py --history HEAD
./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
python -B tools/verify_spatial.py --apk app/build/outputs/apk/debug/app-debug.apk
python -B tools/test_catalog.py app/build/outputs/apk/debug/app-debug.apk
```

Android instrumentation checks require a disposable emulator or an explicitly identified test device; never run them against a device with valuable app data. The [README](README.md) lists the available exercises. For changes to Android/Spatial run paths, include device or emulator results separately from build-only results.

If you change toolchain packages, preserve the manifest and archive hashes and update the notices. Do not silently repackage binaries from another source.

Use a full clone for the history check. Keep vendor archives, debug symbols and APKs out of Git. Before updating the Spatial manifest, compare all five files against the public release using [the Spatial checks](docs/PICO-SPATIAL.md#复核-sdk-来源). Check the staged paths before committing.

## Commit and PR basics

- Prefer small, atomic commits with clear messages.
- Describe behavior changes, affected platforms and exact validation commands in the pull request or issue.
- Do not update the Vibe Lab release branch from a feature change unless the release checklist in the README is followed.
- AI-assisted contributions are welcome when the submitter has reviewed the result and remains responsible for what is committed.
