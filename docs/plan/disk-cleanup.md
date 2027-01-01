---
title: "Disk usage and cleanup"
tags:
  - control-lima
  - spec
---

# Disk usage and cleanup

## DL-01 — Inventory (P0)

- [x] Resolve configured Lima/Colima home and profile paths. Inventory VM basedisk/diffdisk, attached persistent data disks and detached known disks, linked to profile, backend, runtime, attachment and ownership evidence.
- [x] Show host free/total and physical allocated bytes separately from virtual/apparent capacity; account for sparse files and shared bases without double counting. Mark unknown or unavailable numbers explicitly.
- [x] Show guest filesystem usage, Docker system/df (images, containers, volumes, build cache), and equivalent read-only metrics for supported runtimes separately. Logical guest usage does not equal reclaimable host space.
- [x] Stopped profiles: host measurements available, guest metrics unavailable/stale; never start a VM just for inventory. Preserve disk growth trends (metrics.md).

## DL-02 — Version-aware semantics (P0)

- [x] Detect installed Colima/Lima version, actual profile layout and runtime capabilities independently.
- [x] Handle pre-0.9 single-disk profiles, upgraded legacy profiles, and fresh Colima >=0.9 profiles with separate persistent container data (initial 0.9 support: Docker, containerd, Incus, not Kubernetes). Installed version alone does not imply migration or data preservation.
- [x] Handle custom home, multi-profile, detached discs, unknown runtime and stopped states; never infer ownership from a filename. Disable destructive operations when preservation or ownership cannot be established.

### How the inventory decides (DL-01, DL-02)

`DiskInventory` in `server/` reads files and calls `stat`; it runs no `limactl` or `colima` command.

| Question | Source | When it is not clear |
| --- | --- | --- |
| Where is Colima's home? | `COLIMA_HOME`, `~/.colima`, `$XDG_CONFIG_HOME/colima`, `~/.config/colima`, in Colima's own order; its VMs are in `LIMA_HOME` or `<home>/_lima` | the folder of a VM is missing: layout unknown |
| One disk or a separate data disk? | `additionalDisks` in the VM's `lima.yaml`, plus `_config/override.yaml` and `_config/default.yaml` of the Lima home | the file is missing or uses a form the small reader does not know: layout unknown, never a guess |
| Whose data disk is it? | the same key, and the `in_use_by` lock below `_disks/<name>` | two VMs claim it, or lock and config disagree: shown as a problem |
| Is a disk detached? | no config and no lock names it | a VM of that home has an unreadable config, or the lock names a deleted VM: the note says so |
| What does it use? | allocated blocks, file length, and the capacity from the qcow2 header (raw: file length) | `unknown`, and every sum with it is unknown too |

A file that several VMs reach by a hard or symbolic link counts once in `vmsAllocatedBytes`. Copies that
APFS shares block by block (`limactl clone`) cannot be told apart from full copies, so for those the sum is
an upper bound. Guest numbers cover the root filesystem only. Docker reports its own disk use; no
equivalent is read for containerd or Incus, and the page says so.

`colima delete` keeps a separate data disk and removes everything else. ControlLima therefore refuses to
delete a Colima profile while its layout or the owner of a disk is not certain.

### How a VM is removed (DL-03)

`VmRemoval` in `server/` makes one plan per mode. A plan lists the exact files it deletes and keeps, has its own
words to type, and says why it is not offered. `GET .../removal` shows the plans and changes nothing.

| | Keep the data | Delete everything |
| --- | --- | --- |
| To confirm | the VM name | the VM name and the words `and its data` |
| Lima VM with data disks | `limactl delete`, the data disks stay | not offered: Lima keeps data disks; use `limactl disk delete` yourself afterwards |
| Lima VM with one disk or an unknown layout | not offered | `limactl delete`, with a warning that everything may be lost |
| Colima, separate data disk | `colima delete`; only for Docker, containerd and Incus without Kubernetes, read from `colima.yaml` while the profile is stopped | `colima delete --data`; not offered when the profile has a data disk that Colima would leave behind |
| Colima, one disk | not offered | `colima delete` |
| Colima, unknown layout or disputed disk | not offered | not offered |

The request carries the mode, the words and the id of the plan. The id covers the state of the VM, its runtime,
layout, and the path, identity and owners of every disk file. The server makes the plan again when the request
arrives and once more, after a fresh listing, right before the command; another id stops the removal. There is
no fallback from one mode to the other: a request without a mode is refused.

Afterwards the server looks at the files again. It reports what they used and the free space of the host before and
after. If a file that should be gone is still there, or a kept one is missing, the action fails and names it, also
when the command reported success (Colima skips the data disk when its own records do not know it; Colima before
0.9 has no `--data`). Nothing is tried a second time. A kept data disk is not a backup.

### How a cleanup runs (DL-03)

The dry run lists what would go and returns a `plan` that names this scope. The real run needs the plan and the
confirm word, looks at the scope again and deletes nothing when it has changed. Real runs wait for each other.
`bytes` is what the tool reports, `hostFreedBytes` is the measured change of the files on the host; the second is
often 0 until the guest is trimmed, and it can be negative. The dry run of a trim calls `fstrim --dry-run` in the
guest, so a guest without `fstrim` or without passwordless sudo fails there. The build cache has no item list, so its
plan covers the profile only. Volumes that no container uses are listed by name and never deleted, and neither are
detached disks.

## DL-03 — Reclaim and explicit cleanup outcomes (P1)

- [x] Guest cleanup: suggest measured dangling images, stopped containers, build cache; list unused volumes but never automatically delete them. Retain old backup and metrics-history suggestions.
- [x] Host reclamation: distinguish unused guest bytes, potential sparse-file reclamation, and actual measured change in host allocation/free space; fstrim is explicit and capability-gated. No unsupported estimate or guarantee.
- [x] VM-only removal preserving confirmed persistent data: show exact VM and data disk paths, affected profile, runtime/version and verification. Preservation is not guaranteed backup/recovery. Do not offer where layout/semantics are unknown.
- [x] Full profile removal including container data: separate explicit irreversible action with its own scoped confirmation and data-loss warning; no silent fallback from preserve mode.
- [x] Every cleanup is a dry run first, admin only, fresh scope-specific confirmation, audit. Revalidate profile/attachment/state immediately before execution; reject changed scope, surface partial failures, refresh host/guest measurements. Detached/orphan/unknown disks never auto-deleted.

## DL-04 — Test matrix (P0/P1)

Use injected inventory/runtime/operation adapters and canned outputs; tests must not delete real VM or container data.

`DiskInventoryTest` covers the rows up to "Sparse files, shared base"; `VmRemovalTest` covers the preservation
mode and the rows after that. Both build their folders in a temporary directory and answer every command from a
script, so no real VM or container is touched. `ApiTest` checks the roles.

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

- [x] Unit tests for parsing, version/layout detection, accounting, plan validation.
- [x] Contract tests per runtime with fixtures, including dry-run zero mutations and cancellation.
- [x] Document preservation versus deletion behavior and prove tests touch no real VM data.

## References

- [Colima v0.9.0 persistent disk](https://github.com/abiosoft/colima/releases/tag/v0.9.0#persistent-disk)
- [Colima FAQ](https://github.com/abiosoft/colima/blob/main/docs/FAQ.md)
- [Lima disk configuration](https://lima-vm.io/docs/config/disk/)
- [Lima internals](https://lima-vm.io/docs/dev/internals/)
