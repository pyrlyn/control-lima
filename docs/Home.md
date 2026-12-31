---
title: ControlLima documentation
tags:
  - control-lima
  - moc
---

# ControlLima documentation

Map of the vault. The repository root is the vault; notes live in `docs/`.

## Start here

- [[docs/Overview|Overview]]: what ControlLima is and what works today.
- [[docs/Architecture|Architecture]]: components, request pipeline, background loops, data on disk.
- [[Modules]]: one section per Gradle module.
- [[Build]]: toolchain, build, test, CI.
- [[Usage]]: commands, options, configuration.

## Product plan (specs)

Index: [[docs/plan/README|Product plan]] (goals, non-goals, phases).

What is left to do, by priority: [[remaining-work|Remaining work]].

| Area | Notes |
|---|---|
| Structure | [[docs/plan/architecture\|architecture]], [[api]], [[settings]], [[testing]], [[risks]] |
| Access and safety | [[auth]], [[security]], [[privacy-telemetry]] |
| Observing | [[docs/plan/metrics\|metrics]], [[docs/plan/alerts\|alerts]], [[docs/plan/logs\|logs]] |
| Inventory | [[docs/plan/images\|images]], [[docs/plan/ports-network\|ports-network]], [[docs/plan/kubernetes\|kubernetes]], [[disk-cleanup]] |
| Managing VMs | [[backup-restore]], [[docs/plan/templates\|templates]] |
| Front ends | [[cli-tui]], [[desktop-app]], [[ui-restyle]], [[i18n-accessibility]] |
| Shipping | [[packaging-updates]] |

## Pages (one note per screen)

Index: [[docs/pages/README|Pages]]. The list matches the `Page` enum in
[App.kt](../web/src/commonMain/kotlin/controllima/web/App.kt).

| Group | Notes |
|---|---|
| Inventory | [[docs/pages/overview\|overview]], [[vms]], [[vm-detail]], [[containers]], [[container-detail]], [[docs/pages/images\|images]], [[docs/pages/kubernetes\|kubernetes]], [[docs/pages/ports-network\|ports-network]] |
| Observe | [[docs/pages/metrics\|metrics]], [[docs/pages/alerts\|alerts]], [[docs/pages/logs\|logs]] |
| Manage | [[docs/pages/templates\|templates]], [[backups]], [[settings-access]] |
| Dialogs | [[confirm-dialog]] |

## Root files

- [README.md](../README.md): short introduction and quick start.
- [AGENTS.md](../AGENTS.md): rules for contributors, including the documentation rules.
- [PROMPT.md](../PROMPT.md): the implementation prompt the project was built from.

## Review notes

- [[2026-12-27-review-notes|Review notes (Dec 27)]]: remarks from the review of Dec 27, 2026.
