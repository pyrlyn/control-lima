---
title: Remaining work
tags:
  - control-lima
  - reference
---

# Remaining work

As of 2026-12-31 the MVP, v1 and v2 phases of the [[docs/plan/README|product plan]] are in the code
and CI on `main` is green, but nothing has been released: the version is `0.1.0-SNAPSHOT`. What is
left is the first release, version-aware disk accounting and some hardening. The plan notes stay the
record of detail; this note puts the open parts in order.

## P1: first release

- [ ] **Release 0.1.0.** Choose a license (the README says "TBD"), publish the `:cli:installDist` zip
  with checksums on GitHub Releases and add a Homebrew formula. Done when a clean machine can install
  and start `control-lima` from the tap. Source: [[packaging-updates]], [README](../README.md).
- [ ] **Version-aware disk inventory.** Link base, diff and persistent data disks to their VM or
  profile, separate allocated from apparent size, and detect the layout instead of guessing it from
  the version. Done when DL-01, DL-02 and their fixtures pass. Source: [[disk-cleanup]].

## P2: planned scope

- [ ] **Safe disk reclaim.** VM-only removal that keeps confirmed data, full removal as a separate
  action, and a measured result after each cleanup. Done when DL-03 and the DL-04 matrix pass.
  Depends on the inventory. Source: [[disk-cleanup]].
- [ ] **Clean up restore copies and sessions.** Copies kept before a restore are never listed or
  pruned, and expired sessions stay in memory until used. Done when both are bounded and
  [[security]] says that a restart ends all sessions. Source: [[2026-12-27-review-notes]].
- [ ] **Tool versions.** Warn when `limactl` or `colima` is outside the tested range, and add the opt-in,
  read-only `integrationTest` task. Today only a missing `limactl` gives a warning.
  Source: [[docs/plan/settings|settings]], [[risks]], [[testing]].

## P3: polish

- [ ] **Desktop app.** Start at login, then a signed and notarized DMG, which needs an Apple developer
  account. Source: [[desktop-app]].
- [ ] **Accessibility pass.** Screen reader semantics and a VoiceOver check; few controls carry
  semantics now. Source: [[i18n-accessibility]].
- [ ] **Design links.** The container detail page has no frame yet, and the README still says that the
  Figma file is to be created although [AGENTS.md](../AGENTS.md) links it.
  Source: [[container-detail]].

## In progress

No feature pull request is open. Dependency updates are listed in
[#7](https://github.com/pyrlyn/control-lima/issues/7); Java 27 waits there for its checks.
