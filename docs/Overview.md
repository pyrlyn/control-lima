---
title: ControlLima overview
aliases:
  - Project overview
tags:
  - control-lima
  - overview
---

# ControlLima overview

ControlLima is a local control panel and dashboard for [Lima](https://lima-vm.io) VMs,
[Colima](https://github.com/abiosoft/colima) profiles and the containers and images inside them. One
command starts a web UI on `127.0.0.1` that shows VMs, containers, ports, IPs, images and live load,
and lets the user start, stop, rename, clone, back up and delete them. It wraps `limactl`, `colima`
and the Docker Engine API; it does not replace them.

> [!note]
> This note describes the project. The Overview *screen* of the web UI is described in
> [[docs/pages/overview|the Overview page note]].

## Who it is for

A developer who runs Lima or Colima on their own Mac or Linux machine and wants one place to see and
manage what is running. It is not a hosted service and not a fleet manager: remote machines can only
be listed read-only over the user's own ssh setup (see [[vms]]).

## Current state

The version in the build is `0.1.0-SNAPSHOT` and nothing has been released. The code implements the
three phases of the [[docs/plan/README|product plan]]:

| Phase | What is in the code |
|---|---|
| MVP | VM and container inventory, ports table, live load over WebSocket, start/stop/delete with type-to-confirm, images, token access, Origin and CSRF checks, protected names, audit log |
| v1 | Metrics history with downsampling and trends, alerts with notification channels, named tokens with roles, optional local users, backups and restore, templates, logs viewer, disk cleanup, settings |
| v2 | Kubernetes (nodes, pods, services, port forwarding), nerdctl containers in Lima VMs, opt-in web terminal, snapshots, `lima.yaml` editing, CLI subcommands, desktop app, read-only remote hosts |

Planned, not built:

- Version-aware disk cleanup: removing a VM while keeping its data disk, and measuring what a cleanup
  really gave back to the host (DL-03 in [[disk-cleanup]]). The inventory of DL-01 and DL-02 is built.
- A single native binary and a signed desktop package. [[packaging-updates]] records the evaluation
  and the decision to stay on the JVM distribution.

The UI is English only ([[i18n-accessibility]]).

## Principles the code enforces

- It listens on localhost only. `ServerConfig` refuses any other host.
- It never starts a VM on its own; a start happens only on an explicit user action.
- Destructive actions need the target's name typed out, and protected names (default `infra-test`)
  cannot be deleted by any role.
- Every external call has a timeout. A VM that the CLI reports as running but that does not answer a
  probe is shown as `UNRESPONSIVE`.
- Tools are read through machine formats (`--json`, the Docker Engine API, the Kubernetes API), never
  through human-readable tables. The one exception is the single line of `colima --version`: Colima has
  no JSON form of its version, and any other answer counts as unknown.

See [[security]] and [[auth]] for the reasoning, and [[docs/Architecture|Architecture]] for where
each rule lives in the code.

## Relation to other Pyrlyn projects

The UI theme follows the Pyrlyn UI kit through the Figma file named in
[AGENTS.md](../AGENTS.md), and Renovate uses the shared preset from `pyrlyn/.github`
([renovate.json](../renovate.json)). The build has no code dependency on another Pyrlyn repository.
