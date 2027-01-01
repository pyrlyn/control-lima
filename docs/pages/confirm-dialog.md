---
title: "Confirm destructive action dialog"
tags:
  - control-lima
  - reference
---

# Confirm destructive action dialog

Figma: https://www.figma.com/design/QgRQevknzGb74dkcz4FfAN/ControlLima?node-id=1-620 (dark), https://www.figma.com/design/QgRQevknzGb74dkcz4FfAN/ControlLima?node-id=1-2651 (light)

## Purpose
Shared dialog for delete, restore, prune and VM rename.

## Data shown
What will happen (target, source, size to be freed, data lost), a text field "Type <name> to confirm", protected-name notice.
For a VM the dialog lists every file that is deleted and every data disk that is kept, with the paths. It opens in the mode that keeps the data and says why when that mode is not offered. Deleting the data as well is a separate button with its own warning and its own words to type (`<name> and its data`); changing the mode clears the field. See [[disk-cleanup]].

## Actions
Confirm (enabled only when the typed text equals the name exactly), cancel (Esc).

## States
- **Empty:** n/a.
- **Loading:** confirm button spinner while the request runs.
- **Error:** server error shown inline (e.g. 409 protected, 422 name mismatch).
- **Unresponsive:** for an unresponsive VM, warns that delete may need force stop first.

## API
Whatever the calling action uses; the body always carries `confirmName`. Deleting a VM and a disk cleanup also carry the `plan` of their preview.

## Implementation
`ConfirmDialog` in `web/.../Ui.kt`, shared by every destructive action. Confirm stays disabled until the typed text matches exactly (`Confirm.matches` from `shared/`); protected names show a blocking banner instead of the input. Esc closes the dialog.
