# Developing StaffGen

## Source layout

| Package | Responsibility |
| --- | --- |
| `command` | Typed input, durations, case identifiers and page numbers |
| `config` | Validated YAML settings and feature overrides |
| `feature/moderation` | Sanctions, requests, case previews and rank decisions |
| `feature/invhistory` | Snapshot capture, storage, access and inventory browsers |
| `feature/chat`, `feature/team`, `feature/tools` | Staff communication, team reports and in-world tools |
| `gui` | Read-only inventory holders and checked button dispatch |
| `storage` | Ledger, storage providers and transfer utility |
| `activity` | Bounded journal and optional observation |
| `integration`, `compat`, `util` | External APIs, server presentation and safe text rendering |

## Following a moderation request

Start in StaffGen for the Bukkit command entry point and permission gate. CommandInput handles durations, case IDs and page numbers. Moderation owns sanction and revocation rules. CaseBook persists the decision and updates its indexes. A successful write triggers the in-game side effect. Keep writes ahead of notifications so players never see confirmation for an uncommitted case.

CaseStore defines the persistence contract. YamlCases, SqlCases, MongoCases and RedisCases implement it. StorageSettings interprets backend configuration. CaseDocument maps stored fields. Preserve existing record IDs and UUIDs when changing data formats. Closing a case keeps the original reason and actor.

## Server events and threads

StaffTools handles gameplay restrictions. StaffMenu identifies read-only views by inventory holder. StaffChat and StaffGroups manage communication. TeamExtras builds staff reports. The activity package owns optional monitoring and UTC log retention. OfflineInventories owns join, quit and periodic inventory captures. The compat package isolates version-sensitive presentation calls.

Keep entity, inventory and permission operations on the server thread. Submit independent data to bounded workers for persistence or reporting. Recheck current permission and session state before displaying results returned asynchronously. Close workers during plugin shutdown.

## Extending commands

Add command syntax to the help table and a permission with an explicit default in plugin.yml. Implement the behavior in its feature class, reuse CommandInput for validation and register configurable text in the messages resource. Check role hierarchy when changing another player's state. If an action is available from a menu, enforce the same permission when the button is clicked.

For a storage change, check writing a record, reopening the provider, closing that record, and reopening it again. For a server integration change, run the throwaway Paper smoke test in tools against an extracted installation. Build success and live server compatibility are separate results. Include the server build and Java version with each compatibility claim.

## Custom ender chests

A Java plugin can register an `EnderChestProvider` through Bukkit's `ServicesManager` with StaffGen as a dependency. Return the target player's loaded chest view on the server thread, or return null to use the vanilla chest. StaffGen clones the returned items and uses the chest size supplied by the provider. The integration supports chest inventories of 9 to 54 slots. An adapter for WardenMc's multi-page YAML format is separate from this interface.

## WardenMc behavior comparison

The [baseline staff parity audit](wardenmc-parity-audit.md) maps the original commands, menus, role model and background behavior. The [implementation and migration notes](wardenmc-implementation.md) describe what changed since that baseline.

| Skript flow | StaffGen |
| --- | --- |
| `/wban`, `/wmute` with a target and no duration | `/sg ban` and `/sg mute` open the four-row preset selector, collect a custom reason when required, then open the Silent/Public menu. |
| `/winvlog` | `/invhistory` and `/sg invhistory` open UTC days, a timeline, and a read-only snapshot with its saved ender chest. Use ISO dates for direct access. |
| `/winvsee`, `/wendersee` | `/sg invsee`, `/sg endersee` copy inventory contents. Vanilla ender chest has 27 slots. Last-logout views require explicit configuration and permission. |
| Staff chat and private messages | Uses the Skript rank label, small-cap text, colors, gradients and separators. Chat templates are configurable. |
| Freeze and quit | Freeze survives reconnect and opens the notice with a staff help button. `freeze-ban-on-quit` opts into a permanent sanction with the configured reason. |
| Reports and help requests | The report wizard exposes categories, player report types and confirmation. The staff queue offers filters, report details, status changes and optional notes. Changes are stored in the case ledger. |
| Inspect, staff profiles and staff list | Inspect uses the source inventory layout with a read-only copy. Staff profiles and the staff list use the original slots and labels. Rank assignment still uses the shared hierarchy and permissions. |
| Staff settings and access | The settings panel shows editable YAML paths and a reload button. The access panel shows role grants. Changes to YAML and external permissions use the server's usual administrator tools. |
| SkyMine integrations | The original rewards and shards economy, game progression reset, offline player-save edits and direct editing of WardenMc configuration are not bundled. Custom ender chest plugins can register a provider. |

Confirm backend and server version support separately before advertising compatibility. The build descriptor uses the Spigot 1.21 API family.


## Original staff layout

- `gui/warden.yml` holds the original slots, materials, titles, lore, vocabulary and sounds. `gui/staff.yml` can select the previous StaffGen main menu.
- `features/moderation/warden.yml` holds the WardenMc sanction catalog and repeated-offense timing. `features/moderation/prompts.yml` controls the private chat steps.
- `features/chat/warden.yml` holds the original message colors and rank templates.
- `features/tools/warden.yml` holds the Staff Mode hotbar and options. Staff Mode stores its recovery snapshot in the player's Bukkit persistent data and restores it when the session ends or the player returns.
- `features/report/config.yml` defines the public report wizard. The case ledger stores reviews without editing or deleting the original report.
