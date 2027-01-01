---
title: Review notes (Dec 27)
tags:
  - control-lima
  - research
---

# Review notes (Dec 27)

Remarks from a review of `main` on 2026-12-27: security checks (tokens, users, sessions, CSRF, Host and Origin), backups and restore, the Lima provider's command lines and the disk report. Two bugs are fixed in a separate pull request (sessions of a recreated user, the backup size); these are remarks, not bugs.

## Pre-restore copies are never pruned

Every restore keeps the file it overwrites under `backups/pre-restore/` ([BackupService.kt](../../server/src/main/kotlin/controllima/server/backup/BackupService.kt) line 301), but nothing ever deletes them: the schedule's `keep` applies only to scheduled archives, and the backups page neither lists nor deletes these copies. They grow with each restore and can only be found on disk.

Suggestion: list them on the backups page with a delete action, or keep only the newest few per label.

Done: each restore leaves the newest 10 copies of every file.

## Sessions live only in memory

`AccessControl.sessions` ([Access.kt](../../server/src/main/kotlin/controllima/server/security/Access.kt) line 179) is a map in the server process, so every restart signs every multi-user session out, and expired sessions are removed only when they are used again, so the map keeps one entry per login that is never reused for up to the process lifetime.

Suggestion: drop expired entries on each login (or on a timer); document in the security plan that a restart ends all sessions, since that is a reasonable choice for a local tool.

Done: a sign-in drops expired sessions, and [[security]] says that a restart ends all of them.
