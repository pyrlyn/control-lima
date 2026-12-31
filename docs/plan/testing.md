---
title: "Testing"
tags:
  - control-lima
  - spec
---

# Testing

- Unit tests per module test only that module; other modules are faked through their interfaces.
- Providers: recorded JSON fixtures in `src/test/resources` for several `limactl`/`colima`/Docker versions;
  a fixture per state (running, stopped, broken, missing fields, unknown fields).
- `CommandRunner`: real processes (`sh -c`) for timeout and kill behavior.
- Server: Ktor test host with fake providers (auth, Origin, error mapping, protected names).
- Web: page state logic in plain Kotlin view models tested on jvm; screenshot tests later.
- No test of the default build runs real `limactl`, `colima` or Docker, and no test at all starts a VM.
- The opt-in `:server:integrationTest` task runs read-only `limactl` and `colima` commands against the
  developer's machine, through the real providers. A runner in the test refuses every other command.
  Neither `check` nor `build` depends on it ([[Build]]).
- The tested version range of each tool is recorded in one place, `ToolVersions` in `:shared`. It rests on
  the fixtures and on comparing the JSON fields and commands ControlLima uses in the tools' source. To add
  a release: install it, run `integrationTest`, widen the range when it passes.
- CI: `ci/cue` → `.github/workflows/ci.yml`: build + tests, web distribution.
