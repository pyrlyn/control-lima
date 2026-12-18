---
title: Usage
tags:
  - control-lima
  - guide
---

# Usage

ControlLima is not released yet, so it is run from a checkout. Toolchain and build commands are in
[[Build]].

## Requirements

- JDK 21.
- `limactl` on the `PATH` for Lima VMs; `colima` for Colima profiles. A missing `colima` is not an
  error on a Lima-only machine.

## Start the web UI

```sh
./gradlew :cli:run --args='--open'
./gradlew :cli:run --args='--port 9000 -- --debug'   # everything after -- goes to limactl and colima
```

Or build the launcher once and use it directly:

```sh
./gradlew :cli:installDist
cli/build/install/control-lima/bin/control-lima --open
```

The server prints a URL of the form `http://127.0.0.1:8787/?token=<random>`. The token is created
for each launch and is needed on every API call; open the printed URL, or pass `--open`.

`./gradlew :desktop:run` starts the desktop app instead: the same UI in a window with a menu bar
item, and the server inside the same process.

> [!warning]
> ControlLima never starts a VM on its own. Starting, stopping and deleting happen only when you
> ask, and deleting needs the VM's name typed out.

## Commands

```
control-lima [command] [options] [-- <args passed to limactl/colima>]
```

| Command | What it does |
|---|---|
| `serve` (default) | start the server on `127.0.0.1` and print the URL |
| `status [--json]` | VMs and containers, as tables or JSON |
| `token create --name <n> --role viewer\|operator\|admin [--expires <days>d]` | create a named token; the secret is printed once |
| `token list` | list named tokens |
| `token revoke <id\|name>` | revoke a token |
| `backup [vm...] [--redact]` | back up VM configs and ControlLima settings; prints the backup id |
| `restore <backup-id> --target <vm> [--target <vm>...] --confirm <name> [--new-name <n>]` | restore from a backup |
| `top` | live CPU, memory and network per VM and container, refreshed every 2 s (Ctrl-C to quit) |
| `help` | show the usage text |

Examples:

```sh
control-lima status --json
control-lima token create --name ci --role viewer --expires 30d
control-lima backup dev --redact
control-lima restore <backup-id> --target vm:lima/dev --confirm dev
```

Notes:

- `backup` without names backs up every VM. `--redact` masks values that look like secrets; without
  it the command warns when it stored possible secrets as they are.
- `restore --target` takes a VM name or a target id such as `vm:lima/dev`. `--confirm` is the VM
  name, the new name, or the backup id when there are several targets. Restore never starts a VM.
- `--expires` takes 1 to 3650 days, written like `30d`.

## Options

Global options work before or after the command.

| Option | Meaning |
|---|---|
| `--port <n>` | HTTP port on `127.0.0.1`, 1 to 65535 (default 8787) |
| `--lima-home <dir>` | `LIMA_HOME` for `limactl`, absolute path (default: `limactl`'s own) |
| `--colima-profile <name>` | default Colima profile (default: from settings) |
| `--data-dir <dir>` | data directory, absolute path (default `~/.local/share/control-lima`) |
| `--open` | open the browser after start |
| `-h`, `--help` | show the usage text |

## Exit codes

| Code | Meaning |
|---|---|
| 0 | ok |
| 1 | error |
| 2 | usage error |
| 3 | Lima or Colima unavailable |

`status` exits with 3 when every Lima home failed and no Lima VM was listed.

## Access

- The launch token gives the admin role for that launch.
- Named tokens (`clt_<id>_<secret>`) carry a role: viewer, operator or admin, each including the
  ones before it. They are stored hashed. Clients send a token in the `X-ControlLima-Token` header.
- Local user accounts are optional (multi-user mode in settings).
- The web terminal is off by default, admin only, and every session is audited.

Details are in [[auth]] and [[settings-access]].

## Configuration

Settings are edited on the Settings & Access page and stored in
`~/.config/control-lima/config.json` (`$XDG_CONFIG_HOME` is honoured). They cover extra Lima homes,
Colima profiles, the paths of `limactl` and `colima`, Docker socket overrides, extra arguments for
both tools, sampling intervals, the probe timeout, protected names, metrics retention, theme and
units, the update check, multi-user mode, the web terminal, remote hosts, the backup schedule and
redaction patterns. Every write is validated; an invalid file falls back to the defaults.

`--lima-home`, `--colima-profile` and the arguments after `--` override settings for one launch.
The settings are specified in [[settings]]; where the files live is in
[[docs/Architecture#Data on disk|Architecture]].

## Keyboard

Press `g` and then a page key to switch pages (`o` Overview, `v` VMs, `c` Containers, `i` Images,
`k` Kubernetes, `p` Ports, `m` Metrics, `a` Alerts, `l` Logs, `t` Templates, `b` Backups,
`s` Settings). `/` focuses the search field of the current page.
