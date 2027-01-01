---
title: Build and test
tags:
  - control-lima
  - guide
---

# Build and test

## Toolchain

Versions come from [mise.toml](../mise.toml), the Gradle wrapper and
[gradle/libs.versions.toml](../gradle/libs.versions.toml).

| Tool | Version | Where it is set |
|---|---|---|
| JDK | Temurin 21 | `mise.toml`; every module sets `jvmToolchain(21)` |
| Gradle | 9.8.2 | `mise.toml` and `gradle/wrapper/gradle-wrapper.properties` (keep them in step) |
| Kotlin | 2.4.21 | `libs.versions.toml` |
| Compose Multiplatform | 1.12.2 (Material 3 1.9.0) | `libs.versions.toml` |
| Ktor | 3.6.1 | `libs.versions.toml` |
| kotlinx.coroutines / serialization | 1.11.0 / 1.13.0 | `libs.versions.toml` |
| Exposed / sqlite-jdbc | 1.6.1 / 3.54.1.0 | `libs.versions.toml` |

`mise install` installs the JDK and Gradle. Versions live only in
`libs.versions.toml`; a new dependency needs approval (see [AGENTS.md](../AGENTS.md)).

## Commands

```sh
./gradlew build                               # all modules, all tests, web bundle packed into the CLI jar
./gradlew :web:wasmJsBrowserDistribution      # web bundle alone: web/build/dist/wasmJs/productionExecutable
./gradlew :cli:installDist                    # cli/build/install/control-lima/bin/control-lima
./gradlew :cli:run --args='--open'            # run from source and open the browser
./gradlew :desktop:run                        # run the desktop app
./gradlew :server:integrationTest             # opt-in: read-only commands against the installed limactl and colima
bash ci/cue/gen.sh                            # regenerate .github/workflows/*.yml
```

`mise run start` is the same as `./gradlew :cli:run --args='--open'`, and `mise run ci` runs
`bash ci/cue/gen.sh`.

`./gradlew build` must pass before a change is done.

## How the web app gets into the CLI

`:web` exposes its production bundle as the `webDistElements` configuration. `:cli` consumes it in the
`packageWeb` task, which copies the bundle under `web/` in the CLI's resources. The server's
`StaticFiles` serves `web/<file>` from the classpath, and any path without a file extension gets
`index.html`.

## Tests

- JVM modules use `kotlin("test")` on the JUnit Platform. `:shared` has `commonTest`; its wasmJs
  browser test task is disabled, as is the one in `:web`.
- A module's tests test only that module; other modules are replaced by fakes of their interfaces.
  Cross-module tests live in `server` and `cli`.
- `:server:integrationTest` is the one task that runs the installed `limactl` and `colima`, and only
  `info`, `list --json`, `status --json` and `--version`. It has its own source set, no other task depends
  on it, and a tool that is not on the `PATH` is skipped. Run it before widening a range in
  [ToolVersions.kt](../shared/src/commonMain/kotlin/controllima/shared/ToolVersions.kt).
- Provider tests read recorded fixtures from `src/test/resources`. They never run `limactl`, `colima`
  or Docker and never start a VM. `ScriptedRunner` (test fixtures of `:providers:process`) is the
  shared fake `CommandRunner`.
- Server tests mount the app on the Ktor test host (`ApiTest`, `SecurityTest`, `KtorSmokeTest` and
  others).

The test strategy is specified in [[testing]].

## CI

[.github/workflows/ci.yml](../.github/workflows/ci.yml) is generated from
[ci/cue](../ci/cue); never edit the YAML by hand. It runs on pushes to `main` and on pull
requests, with one job on `ubuntu-latest`:

1. Check out, set up Temurin 21 and Gradle.
2. `./gradlew build :cli:installDist --console=plain`
3. Check that the CLI jar contains `web/index.html`.

There is no separate lint task in the build.
