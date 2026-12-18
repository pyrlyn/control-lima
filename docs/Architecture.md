---
title: ControlLima architecture
aliases:
  - Code architecture
tags:
  - control-lima
  - architecture
---

# ControlLima architecture

This note describes the code as it is. The original design, including parts that were written before
the code existed, is in [[docs/plan/architecture|the architecture spec]]; the HTTP contract is in
[[api]].

## Components

```mermaid
flowchart LR
    browser["Browser UI<br/>web (wasmJs)"]
    desktop["Desktop app<br/>desktop + web (jvm)"]
    cli["control-lima<br/>cli"]
    server["server<br/>Api + services"]
    shared["shared<br/>models, routes, ApiClient"]
    process["providers/process<br/>CommandRunner"]
    lima["providers/lima"]
    colima["providers/colima"]
    docker["providers/docker"]
    kube["providers/kube"]
    host["providers/host"]
    store[("data dir<br/>SQLite, audit log,<br/>tokens, backups")]

    browser -- "HTTP /api, WebSocket /ws" --> server
    desktop -- "HTTP on a loopback port" --> server
    cli -- "in-process" --> server
    browser -.-> shared
    server -.-> shared
    server --> lima --> process
    server --> colima --> process
    server --> host --> process
    server --> docker
    server --> kube
    server --> store
    process -- "limactl, colima, ssh, lsof" --> tools["host tools"]
    docker -- "Engine API on a unix socket" --> dockerd["Docker in Colima"]
    kube -- "HTTPS" --> k8s["Kubernetes API"]
```

- **Front ends.** The browser UI and the desktop app are the same Compose Multiplatform code in `web`
  (`commonMain`), with thin platform glue. Both talk to the server through `ApiClient` from `shared`
  over an `HttpTransport` (XHR in the browser, the JDK HTTP client on the desktop). The CLI
  subcommands do not use HTTP: they build the same services in-process.
- **Server.** `ControlLimaServer` builds every service once, starts the background loops and the
  HTTP server, and owns their lifetimes. `Api` holds framework-free handlers behind the `HttpApp`
  interface; `KtorHttpServer` is the only file that knows Ktor's server API.
- **Providers.** One module per external system. Each exposes an interface (`LimaProvider`,
  `ColimaProvider`, `DockerProvider`, `KubeClient`, `HostProvider`) and one implementation. The
  server reaches them through `Backends`, which builds providers from the current settings and the
  launch overrides.

## Library boundaries

Every third-party library sits behind an interface owned by the project, and only the adapter file
imports the library. This keeps the rest of the code testable with fakes and the libraries
replaceable.

| Interface | Adapter | Library |
|---|---|---|
| `HttpServer`, `HttpApp` | `server/http/KtorHttpServer.kt` | Ktor server (Netty, WebSockets) |
| `HttpPoster` | `server/alerts/KtorHttpPoster.kt` | Ktor client (CIO) |
| `KubeHttp` | `providers/kube/KtorKubeHttp.kt` | Ktor client (CIO) |
| `MetricsStore` | `server/metrics/SqliteMetricsStore.kt` | Exposed, sqlite-jdbc |
| `CommandRunner` | `ProcessCommandRunner` | JDK `ProcessBuilder` |
| `DockerTransport` | `UnixSocketTransport` | JDK unix sockets |

Where no approved library exists the project carries a small implementation instead: a kubeconfig
YAML subset reader (`KubeconfigYaml`), PEM key conversion (`KubePem`), a ustar reader and writer for
backups (`Tar`), a VT100 screen for the web terminal (`TerminalScreen`) and chart math for Canvas
charts (`ChartMath`).

## Request pipeline

`Api.dispatch` checks every request in a fixed order:

1. `GET /health` answers without authentication.
2. Host and Origin are checked against the server's own loopback addresses (DNS rebinding guard).
3. Paths outside `/api/` are static files of the web app; only `GET` and `HEAD` are allowed.
4. `POST /api/login` is handled before authentication (local accounts, when multi-user mode is on).
5. The caller is authenticated by the `X-ControlLima-Token` header or a session cookie. A failure is
   written to the audit log and answered with `401`.
6. The route is matched and the caller's role is compared with the route's role (viewer, operator,
   admin; each includes the ones before it).
7. Writes need a valid `X-CSRF-Token`, an HMAC bound to the credential.
8. The handler runs on the IO dispatcher. Every write is recorded in the audit log with its outcome
   and duration.

Every response gets security headers, including a Content-Security-Policy that allows only the
server's own origin. Errors from providers map to `502`, or `504` when the message says the call
timed out.

WebSocket paths start with `/ws/`: `/ws/stats`, `/ws/events`, `/ws/logs` and `/ws/terminal`. The
token may be passed as `?token=` only for the first page load and for WebSockets, because browsers
cannot set headers on a WebSocket.

## Long-running actions

Start, stop, pull, restore and create-from-template run through `ActionManager`. The request answers
`202` with an action id, progress is pushed on `/ws/events` through `EventBus`, and the final state
is available at `GET /api/actions/{id}`. One action runs per target at a time; a second one gets
`409`.

## Inventory and VM state

`Inventory` lists Lima VMs from every configured `LIMA_HOME` and Colima VMs in parallel, and keeps
the result as a snapshot. A source that fails becomes an entry in the list's `errors`, so the other
source still shows; a missing `colima` binary is not reported as an error.

Probes run on their own coroutine per running VM, never on the request path. A VM that the CLI
reports as running but that does not answer is reported as `UNRESPONSIVE`. `VmStatus` has five
values: `RUNNING`, `STOPPED`, `BROKEN`, `UNRESPONSIVE`, `UNKNOWN`.

`ContainerInventory` keeps containers per Colima profile, cached briefly. Running Lima VMs whose
guest has `nerdctl` appear as extra container profiles named `lima:<vm>` (`NerdctlProfiles`).

## Live stats and metrics history

```mermaid
flowchart LR
    ssh["ssh session per running VM<br/>reads /proc"] --> collector[StatsCollector]
    dockerstats["Docker stats per running container"] --> collector
    collector --> ring["ring buffer<br/>300 samples per target"]
    collector --> ws["/ws/stats"]
    collector --> store["MetricsStore"]
    store --> tiers["raw → 1 min → 15 min → 1 h"]
    store --> alerts[AlertEngine]
```

`StatsCollector` keeps one persistent ssh session per running VM, through Lima's generated
`ssh.config`, and polls Docker stats for at most 50 running containers. Targets that a client
watches are sampled at the live interval (default 2 s), the rest at the background interval
(default 15 s).

Samples are appended to `MetricsStore`. `SqliteMetricsStore` is the default; if the SQLite native
library cannot load, the server falls back to `FileMetricsStore`, which writes fixed-size records to
append-only files. Both share the downsampling in `TieredMetricsStore`. When a VM leaves the
`UNRESPONSIVE` state the server marks a gap, so charts do not draw a line across that period.

## Background loops

`ControlLimaServer.start` launches these loops, each isolated from the others' failures:

| Interval | Work |
|---|---|
| 1 min | `MetricsStore.maintain()` (closes downsampling buckets whose period ended) |
| 30 s | refresh the container lists |
| 1 min | read restart counts of up to 50 running containers, for restart-loop alerts |
| 1 h | run the backup schedule |
| 1 h | the update check (off unless enabled in settings) |

`AlertEngine` evaluates rules on its own tick from a snapshot of VMs, containers, latest samples,
host free space, trends, restart history and unexpected exits. Alerts only notify; they never act on
a VM.

## Data on disk

`DataPaths` resolves two directories and creates them with mode `0700`; files are written through a
temp file and an atomic move with mode `0600`.

| Path | Content |
|---|---|
| `$XDG_CONFIG_HOME/control-lima/config.json` (default `~/.config/control-lima/`) | settings, validated on every write |
| `$XDG_DATA_HOME/control-lima/` (default `~/.local/share/control-lima/`) | everything below |
| `audit.log` | audit log, JSON lines |
| `tokens.json`, `users.json` | named tokens (hashed) and optional local accounts |
| `metrics.db`, `metrics/` | SQLite metrics history, and the file-store fallback |
| `backups/`, `templates/`, `alerts/`, `tmp/` | backups, custom templates, alert rules and channels, scratch space |
| `secrets.properties` | notification secrets on Linux; macOS uses the Keychain instead |

With `--data-dir <dir>` the data directory is `<dir>` and the config directory is `<dir>/config`.

## Launch

`control-lima serve` parses the flags, creates a random launch token, builds `ControlLimaServer`,
starts it on `127.0.0.1` and prints the URL with the token. The desktop app does the same on a free
loopback port and keeps the token inside the process.

The web app reads the token from the URL, removes it from the address bar and history, and keeps it
in memory and in `sessionStorage` so a reload of the tab keeps working.
