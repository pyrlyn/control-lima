---
title: Modules
tags:
  - control-lima
  - module
---

# Modules

The Gradle build has eleven modules, listed in [settings.gradle.kts](../settings.gradle.kts). All
JVM code targets JDK 21. How they fit together is in [[docs/Architecture|Architecture]].

```mermaid
flowchart TD
    cli --> server
    desktop --> server
    desktop --> web
    cli -. "bundles the wasmJs build" .-> web
    web --> shared
    server --> shared
    server --> lima["providers/lima"]
    server --> colima["providers/colima"]
    server --> docker["providers/docker"]
    server --> kube["providers/kube"]
    server --> host["providers/host"]
    lima --> process["providers/process"]
    colima --> process
    host --> process
    lima --> shared
    colima --> shared
    docker --> shared
    kube --> shared
    host --> shared
```

## shared

Kotlin Multiplatform (jvm and wasmJs). The contract between the server and the UI, plus logic that
both sides need.

- [Models.kt](../shared/src/commonMain/kotlin/controllima/shared/Models.kt),
  [FeatureModels.kt](../shared/src/commonMain/kotlin/controllima/shared/FeatureModels.kt),
  [KubeModels.kt](../shared/src/commonMain/kotlin/controllima/shared/KubeModels.kt),
  [VmEditModels.kt](../shared/src/commonMain/kotlin/controllima/shared/VmEditModels.kt),
  [AccessModels.kt](../shared/src/commonMain/kotlin/controllima/shared/AccessModels.kt):
  serializable models (`Vm`, `Container`, `Image`, `StatsSample`, `Settings`, `AlertRule`, `Role`
  and the request and response bodies).
- [ApiRoutes.kt](../shared/src/commonMain/kotlin/controllima/shared/ApiRoutes.kt): API paths, header
  names, `ProtectedNames`, `BuildInfo.VERSION`, target ids (`Targets`) and name validation (`Names`).
- [ApiClient.kt](../shared/src/commonMain/kotlin/controllima/shared/ApiClient.kt): the typed client
  over the `HttpTransport` interface.
- [UiLogic.kt](../shared/src/commonMain/kotlin/controllima/shared/UiLogic.kt): `Format`, `Confirm`
  (the type-to-confirm rule, also checked by the server), `LineDiff`, `ChartMath`, `VmTable`,
  `SampleWindow`.
- [ToolVersions.kt](../shared/src/commonMain/kotlin/controllima/shared/ToolVersions.kt): the tested
  version range of Lima and of Colima, and the warning for a version outside it.
- [Terminal.kt](../shared/src/commonMain/kotlin/controllima/shared/Terminal.kt): `TerminalScreen`, a
  small VT100/xterm screen for the web terminal.

Depends on kotlinx.serialization only.

## server

The HTTP API and every service behind it. JVM.

- [ControlLimaServer.kt](../server/src/main/kotlin/controllima/server/ControlLimaServer.kt): builds
  the services, starts the background loops and the HTTP server.
- [Api.kt](../server/src/main/kotlin/controllima/server/Api.kt): `Services`, the request pipeline,
  routes, WebSocket upgrades, `StaticFiles`, `AboutService`. Kubernetes and VM-editing routes are in
  `ApiKube.kt` and `ApiVmEdit.kt`.
- [http/](../server/src/main/kotlin/controllima/server/http): `Request`, `Response`, `Router`,
  `HttpApp`, `HttpServer`, and the Ktor adapter `KtorHttpServer`.
- [security/](../server/src/main/kotlin/controllima/server/security): `AccessControl`, `TokenStore`,
  `UserStore`, `AuditLog`, `Redactor`.
- [Config.kt](../server/src/main/kotlin/controllima/server/Config.kt): `ServerConfig`, `DataPaths`,
  `SettingsStore` with settings validation.
- [Backends.kt](../server/src/main/kotlin/controllima/server/Backends.kt): `Backends`, the one place
  that builds providers from settings and launch overrides.

| Service | File | Role |
|---|---|---|
| `Inventory`, `ContainerInventory` | `Inventory.kt` | VM and container lists, background probes |
| `NerdctlProfiles` | `NerdctlProfiles.kt` | Lima VMs with `nerdctl` as container profiles |
| `ActionManager`, `EventBus` | `Actions.kt` | long-running actions and server events |
| `StatsCollector` | `StatsCollector.kt` | live load |
| `MetricsStore` | `metrics/` | history, downsampling, trends; SQLite and file stores |
| `AlertEngine`, `ChannelStore`, `ChannelNotifier` | `alerts/` | rules, alert lifecycle, notification channels |
| `LogService` | `LogService.kt` | container, Lima, guest and pod logs |
| `BackupService` | `backup/` | config backups as `tar.gz`, restore, schedule |
| `TemplateService` | `TemplateService.kt` | built-in and custom VM templates |
| `DiskService` | `DiskService.kt` | disk usage and cleanup: dry run, then the approved scope |
| `VmRemoval` | `VmRemoval.kt` | deleting a VM with or without its data, by an approved plan |
| `DiskInventory` | `DiskInventory.kt` | which disk files belong to which VM, detached disks, sizes; reads files only |
| `PortsService` | `PortsService.kt` | ports, forwards, IPs, conflicts |
| `VmEditService` | `VmEditService.kt` | `lima.yaml` editing and snapshots |
| `KubernetesService`, `PortForwardService` | `KubernetesService.kt`, `PortForwardService.kt` | clusters and port forwards |
| `TerminalService` | `TerminalService.kt` | opt-in web terminal |
| `RemoteHostsService` | `RemoteHostsService.kt` | read-only VM lists from remote hosts over ssh |

Depends on `shared` and every provider module; Ktor, Exposed and sqlite-jdbc stay inside their
adapter files.

## providers/process

[CommandRunner.kt](../providers/process/src/main/kotlin/controllima/providers/process/CommandRunner.kt):
the `CommandRunner` interface and `ProcessCommandRunner`. Commands are argument lists, never shell
strings. `run` waits at most a timeout (default 10 s) and kills the process tree when it passes;
`stream` and `interactive` start long-lived processes. The module's test fixtures hold
`ScriptedRunner`, the fake used by provider and server tests. JDK only.

## providers/lima

[LimaProvider.kt](../providers/lima/src/main/kotlin/controllima/providers/lima/LimaProvider.kt):
`LimaProvider` and `LimactlProvider` (list, probe, start, stop, delete, rename, clone, create from a
template, snapshots, `limactl validate`), the `LimaJson` parsers and `GuestShell`, which reaches a
guest through Lima's generated `ssh.config`.
[GuestStats.kt](../providers/lima/src/main/kotlin/controllima/providers/lima/GuestStats.kt) parses
the stats stream read from the guest. Depends on `shared` and `providers/process`.

## providers/colima

[ColimaProvider.kt](../providers/colima/src/main/kotlin/controllima/providers/colima/ColimaProvider.kt):
`ColimaProvider` and `ColimaCliProvider` (list, status, start, stop, delete, profile discovery, the
Docker socket path of a profile) and the `ColimaJson` parsers. Colima VMs are Lima instances named
`colima` or `colima-<profile>`. `ColimaHome` finds Colima's home the way Colima does. Depends on `shared` and `providers/process`.

## providers/docker

- [DockerProvider.kt](../providers/docker/src/main/kotlin/controllima/providers/docker/DockerProvider.kt):
  `DockerProvider` and `DockerEngineProvider` over the Engine API (containers, images, stats, logs,
  pull, prune, networks, `system df`), `DockerJson`, `DockerLogDecoder`.
- [UnixSocketTransport.kt](../providers/docker/src/main/kotlin/controllima/providers/docker/UnixSocketTransport.kt):
  `DockerTransport` and its implementation, minimal HTTP/1.0 over a unix socket.
- [NerdctlProvider.kt](../providers/docker/src/main/kotlin/controllima/providers/docker/NerdctlProvider.kt):
  a `DockerProvider` for containerd containers in a Lima VM through the guest's `nerdctl`. It reuses
  the Engine API parsers; images, stats and pruning are Docker-only.

Depends on `shared`, the JDK and kotlinx.serialization.

## providers/kube

Kubernetes without `kubectl` or a Kubernetes library.

- `KubeDiscovery`: finds clusters from kubeconfig files (Colima's context in `~/.kube/config`, the
  kubeconfig Lima's k3s and k8s templates copy from the guest).
- `Kubeconfig`, `KubeconfigYaml`, `KubePem`: reading kubeconfigs, a YAML subset reader, PEM keys.
- `KubeClient`, `HttpKubeClient`, `KubeJson`, `KubeQuantity`: nodes, namespaces, pods, services, pod
  logs, usage from metrics-server when it is installed.
- `KubePortForward`: the `v4.channel.k8s.io` port-forward framing.
- `KtorKubeHttp`: the HTTPS adapter; it trusts only the cluster CA from the kubeconfig.

Sources are in [providers/kube/src/main/kotlin/controllima/providers/kube](../providers/kube/src/main/kotlin/controllima/providers/kube).
Depends on `shared` and the Ktor client.

## providers/host

[HostProvider.kt](../providers/host/src/main/kotlin/controllima/providers/host/HostProvider.kt):
`HostProvider` and `LocalHostProvider` (TCP listeners from `lsof -F`, free disk space, allocated
size of sparse files, process stats, desktop notifications, opening the browser).
[SecretStore.kt](../providers/host/src/main/kotlin/controllima/providers/host/SecretStore.kt):
`KeychainSecretStore` for macOS and `FileSecretStore` elsewhere. Depends on `shared` and
`providers/process`.

## web

The UI in Compose Multiplatform, for the browser (wasmJs) and the desktop (jvm).

- [App.kt](../web/src/commonMain/kotlin/controllima/web/App.kt): the `Page` enum, the shell and
  navigation. [Model.kt](../web/src/commonMain/kotlin/controllima/web/Model.kt): `AppModel` and
  `Screen`.
- Pages: `VmPages.kt`, `DockerPages.kt`, `KubePage.kt`, `OpsPages.kt` (ports, metrics, alerts),
  `LogsPage.kt`, `ManagePages.kt` (templates, backups), `SettingsPage.kt`, `VmEditTabs.kt`,
  `TerminalTab.kt`. Each page has a note under [[docs/pages/README|Pages]].
- `Ui.kt` (shared components, charts, the confirm dialog), `Theme.kt` (design tokens), `Strings.kt`
  (UI strings), `Platform.kt` (`expect` declarations).
- Platform glue: [wasmJsMain](../web/src/wasmJsMain/kotlin/controllima/web) (`Main.kt`, `Net.kt`)
  and [jvmMain](../web/src/jvmMain/kotlin/controllima/web) (`Desktop.kt`).

Depends on `shared` and Compose. IBM Plex Mono ships in the module's resources, so the browser never
fetches a font from a third party.

## cli

The `control-lima` entry point ([Main.kt](../cli/src/main/kotlin/controllima/cli/Main.kt),
[CliOptions.kt](../cli/src/main/kotlin/controllima/cli/CliOptions.kt),
[Commands.kt](../cli/src/main/kotlin/controllima/cli/Commands.kt)). `serve` starts the server; the
other commands build the same services in-process without starting HTTP. The build packs the web
bundle into this module's jar. Commands are listed in [[Usage]].

## desktop

[Main.kt](../desktop/src/main/kotlin/controllima/desktop/Main.kt): a Compose desktop application.
It starts `ControlLimaServer` in-process on a free loopback port and shows the UI from `web` in a
window, plus a menu bar item with the VM list, start and stop, and the number of firing alerts.
Closing the window keeps the app in the menu bar.
