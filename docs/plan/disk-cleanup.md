---
title: "Disk usage and cleanup"
tags:
  - control-lima
  - spec
---

# Disk usage and cleanup

## DL-01 — Inventory (P0)

- [ ] Resolve configured Lima/Colima home and profile paths. Inventory VM basedisk/diffdisk, attached persistent data disks and detached known disks, linked to profile, backend, runtime, attachment and ownership evidence.
- [ ] Show host free/total and physical allocated bytes separately from virtual/apparent capacity; account for sparse files and shared bases without double counting. Mark unknown or unavailable numbers explicitly.
- [ ] Show guest filesystem usage, Docker system/df (images, containers, volumes, build cache), and equivalent read-only metrics for supported runtimes separately. Logical guest usage does not equal reclaimable host space.
- [ ] Stopped profiles: host measurements available, guest metrics unavailable/stale; never start a VM just for inventory. Preserve disk growth trends (metrics.md).

## DL-02 — Version-aware semantics (P0)

- [ ] Detect installed Colima/Lima version, actual profile layout and runtime capabilities independently.
- [ ] Handle pre-0.9 single-disk profiles, upgraded legacy profiles, and fresh Colima >=0.9 profiles with separate persistent container data (initial 0.9 support: Docker, containerd, Incus, not Kubernetes). Installed version alone does not imply migration or data preservation.
- [ ] Handle custom home, multi-profile, detached discs, unknown runtime and stopped states; never infer ownership from a filename. Disable destructive operations when preservation or ownership cannot be established.

## DL-03 — Reclaim and explicit cleanup outcomes (P1)

- [ ] Guest cleanup: suggest measured dangling images, stopped containers, build cache; list unused volumes but never automatically delete them. Retain old backup and metrics-history suggestions.
- [ ] Host reclamation: distinguish unused guest bytes, potential sparse-file reclamation, and actual measured change in host allocation/free space; fstrim is explicit and capability-gated. No unsupported estimate or guarantee.
- [ ] VM-only removal preserving confirmed persistent data: show exact VM and data disk paths, affected profile, runtime/version and verification. Preservation is not guaranteed backup/recovery. Do not offer where layout/semantics are unknown.
- [ ] Full profile removal including container data: separate explicit irreversible action with its own scoped confirmation and data-loss warning; no silent fallback from preserve mode.
- [ ] Every cleanup is a dry run first, admin only, fresh scope-specific confirmation, audit. Revalidate profile/attachment/state immediately before execution; reject changed scope, surface partial failures, refresh host/guest measurements. Detached/orphan/unknown disks never auto-deleted.

## DL-04 — Test matrix (P0/P1)

Use injected inventory/runtime/operation adapters and canned outputs; tests must not delete real VM or container data.

| Fixture | Expected behavior |
| --- | --- |
| Legacy pre-0.9 single disk | Correct accounting; no separate data assumed |
| Fresh >=0.9 Docker/containerd/Incus | Separate VM and data disk, verified preservation mode |
| Upgraded legacy profile | Actual layout wins over version |
| Kubernetes / unknown runtime | Explicit unsupported or read-only degradation |
| Stopped profile | No automatic start; guest metrics stale/unavailable |
| Detached / orphan disk | Separate inventory, no automatic deletion |
| Custom home, multiple profiles | Ownership and no cross-profile changes |
| Sparse files, shared base | Physical versus apparent size, no double count |
| Guest reclaim vs host reclaim | Distinct measurements and results |
| VM preservation vs full removal | Independent dry runs, warnings, confirmation and audit |
| Changed attachment, partial failure | Abort stale plan or report partial result; no destructive retries |
| Permission denied / cancelled | No data mutation |

- [ ] Unit tests for parsing, version/layout detection, accounting, plan validation.
- [ ] Contract tests per runtime with fixtures, including dry-run zero mutations and cancellation.
- [ ] Document preservation versus deletion behavior and prove tests touch no real VM data.

## References

- [Colima v0.9.0 persistent disk](https://github.com/abiosoft/colima/releases/tag/v0.9.0#persistent-disk)
- [Colima FAQ](https://github.com/abiosoft/colima/blob/main/docs/FAQ.md)
- [Lima disk configuration](https://lima-vm.io/docs/config/disk/)
- [Lima internals](https://lima-vm.io/docs/dev/internals/)
