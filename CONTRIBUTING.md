# Contributing to Rufid

Thanks for helping improve Rufid.

Rufid is a small Android utility with a strict goal: write bootable USB media from Android while remaining source-buildable, F-Droid friendly, and clean of copied proprietary app code or opaque payloads.

## AI / LLM Usage and Contribution Philosophy

**All contributions are welcome.**

Before labeling someone's work as "AI slop" or dismissing someone as a "meat proxy," I want to recognize the person behind the contribution. I welcome everyone who considers contributing because they are willing to share the burden of a problem someone else is experiencing.

I am genuinely curious about how future contributors approach problems, what tools they use, which AI models they prefer, and which agents they work with. I encourage you to share these details, not as a requirement, but because I would personally love to learn from your experience.

Regardless of which AI or tools you use, I will review and validate your contributions as a maintainer before taking the next steps. That is my responsibility.

In return, I would deeply appreciate it if you fulfilled your responsibility as a contributor by understanding your contribution, responding to feedback, and taking ownership of your work.

**The tools you use do not define your worth as a contributor. Your willingness to help and take responsibility does.**

Let's build something better together.

## Before Opening an Issue

For bugs, include:

- Rufid version and install source.
- Android device model and Android version.
- USB drive model, capacity, and adapter or hub model if known.
- Whether external power was used.
- Boot source used: ISO/IMG, URL, or FreeDOS.
- Exact error text, last error report, or screenshot.
- Steps to reproduce.
- Whether the action was read-only, backup, verify, write, or format.

For compatibility reports, mention whether the written drive booted on a PC and whether BIOS, UEFI, Secure Boot, or Windows install media was involved.

## Pull Requests

Good pull requests are small, focused, and easy to test. Please include:

- what changed
- why it changed
- how it was tested
- any F-Droid or source-build impact
- any payload provenance or license impact

Avoid adding ads, telemetry, account systems, closed-source binaries, prebuilt native tools without source, or network crash reporters. If a feature needs a bundled tool, native library, image, archive, or generated binary asset, explain how it is built from source or staged from a verified upstream distribution.

## Review and merge

For a behavior change, add or update a test. For a bug fix, try to reproduce
the problem in a test before applying the fix. If verification needs hardware,
record the device, what you checked and what remains untested. Use a file-backed
test disk for write tests whenever possible.

Open a pull request against `main`. Resolve review comments and wait for the
required checks on the current revision. For changes to USB writes, payload
sources or release signing, seek an independent review when a reviewer is
available. Record the review in GitHub so it stays attached to the change.
The repository has one maintainer and does not require a second account to
approve every merge. Automated checks and human reviews are tracked separately.

Use the [security policy](SECURITY.md) for sensitive reports. Keep personal
files, device identifiers and signing material out of logs and screenshots.

## Local Checks

Use JDK 21, Gradle 8.14.9, Android SDK Platform 36, and Build Tools 35.0.0 and 36.0.0. See [Build from source](README.md#build-from-source) for setup and the source-only check.

Once you have staged the payloads, run the full Android verification before sending a pull request.

```bash
gradle --no-daemon :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

For payload and F-Droid work, run the staging script in a Linux/WSL build host:

```bash
export ANDROID_NDK_HOME=/opt/android/android-ndk-r29
export ANDROID_HOME=/opt/android/sdk
export ANDROID_SDK_ROOT=/opt/android/sdk
bash ./scripts/fdroid/stage-source-payloads.sh
gradle --no-daemon :app:assembleRelease
```

If `shellcheck` is available:

```bash
shellcheck -x -S warning .clusterfuzzlite/*.sh scripts/*.sh scripts/payloads/*.sh scripts/fdroid/*.sh scripts/wsl/*.sh scripts/verify/*.sh
```

## Partition layout tests

CI runs a bounded Jazzer test on 10,000 valid partition plans in memory.
It verifies that partition sizes and boundaries survive MBR and GPT encoding,
including disks close to the 32-bit sector limit. It never opens a device.
Jazzer runs in a separate test JVM and adds no runtime dependency to the app.

```bash
gradle --no-daemon -Prufid.includePayloads=false :app:fuzzPartitionLayouts
```

To repeat a run on the same toolchain, pass the seed printed in the log with
`-Prufid.layoutSeed=20261229`, replacing the example value. Add a focused
unit test for any reproducible discrepancy.

To run the same target without an Android SDK, use Docker on Linux x86-64.
The [ClusterFuzzLite JVM build](.clusterfuzzlite/Dockerfile) pins the builder
image and Kotlin compiler. The first build downloads both. Compilation and
the 10,000 checks run with networking disabled and no attached devices.
CI verifies this path when the planner or its build inputs change.

```bash
bash .clusterfuzzlite/check.sh
```

When updating Kotlin, match the compiler version and SHA-256 in the Dockerfile
to the plugin in `build.gradle.kts`.

## Translation

For interface translations, see [docs/TRANSLATING.md](docs/TRANSLATING.md). Contributors do not need a third-party tool.

## Project Constraints

- License: GPL-3.0-or-later.
- No ads, analytics, billing SDKs, or external crash SDKs.
- Payloads must come from pinned source builds or verified upstream distributions.
- F-Droid compatibility is a hard requirement.
- USB write behavior must stay explicit and conservative.
- Clean-room boundaries matter: do not copy decompiled third-party app code, Rufus assets, or APK-extracted binary payloads.
