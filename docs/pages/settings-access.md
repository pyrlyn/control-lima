---
title: "Settings & Access page"
tags:
  - control-lima
  - reference
---

# Settings & Access

Figma: https://www.figma.com/design/QgRQevknzGb74dkcz4FfAN/ControlLima?node-id=1-2230 (dark), https://www.figma.com/design/QgRQevknzGb74dkcz4FfAN/ControlLima?node-id=1-4261 (light)

## Purpose
Configure ControlLima and manage who can do what.

## Data shown
Sections: General (Lima homes, Colima profiles, binaries and versions, passthrough args, polling, units, theme, web terminal for admins (v2, off by default), remote hosts (v2, read-only; one `name ssh-target` per line)), Protected names, Metrics retention and DB size, Disk cleanup, Notifications (link to Alerts), Access (tokens, users, roles), Audit log, About (version, Lima and Colima versions, update check toggle, data dir).

## Actions
Edit settings (admin), add/remove protected names (admin, audited), create/revoke tokens (admin; token shown once), manage users (admin), filter/export audit log (admin), forget metrics history.

## States
- **Empty:** n/a.
- **Loading:** skeleton.
- **Error:** validation errors inline; save failure banner.
- **Unresponsive:** n/a.
- **About warnings:** `limactl` is missing; the installed Lima or Colima is older or newer than its tested range, or is a development build that cannot be compared. A missing Colima shows as "not found" without a warning. The warnings come from `AboutService` and `ToolVersions`.

## API
`GET/PUT /api/settings`, `GET/POST/DELETE /api/tokens`, `GET/POST/DELETE /api/users`, `GET /api/audit`, `GET /api/disk`, `GET /api/session`.

## Disk section
Rules and sources: [[disk-cleanup]].
- **Per VM:** space used on the host, whether the data has its own disk, every disk file with its used size and capacity, and the VMs that share a file. Guest numbers of a VM that is not running show when they were last seen.
- **Total:** all VM disk files, each counted once.
- **Docker:** images, containers, volumes, build cache, and what can be reclaimed inside the VM. That is not host space: the disk file shrinks only after a trim.
- **Disks no listed VM uses:** with the reason when that is not certain. ControlLima never deletes them.
- An unknown number reads "unknown" or "—", never 0.

## Implementation
`SettingsPage` in `web/.../SettingsPage.kt`, tabs General, Protected names, Metrics & disk, Access, Audit log, About. Removing a protected name needs the same typed confirmation as a delete. The disk inventory is `DiskInventoryView` in `web/.../DiskSection.kt`; its words come from `DiskText` in `shared/`. Disk cleanup runs a dry run, then a typed confirmation that is good for that dry run only; afterwards it shows the measured change on the host. Audit CSV export defuses spreadsheet formulas (`Format.csvCell`).
