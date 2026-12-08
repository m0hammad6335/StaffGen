# WardenMC staff implementation and migration

## What was implemented

- The original 15-role ladder and per-action thresholds ship with fresh installs. Profile, staff statistics, reports, and journals have separate access checks. The Access screen supports rank steps, per-player grants, and per-button rank limits.
- Sanctions support bare preset IDs and times, silent/public switches, the original combined punishment menu, evidence and dedicated notices. The default warning steps mute at three active warnings and ban at five. Appeals attach to the sanction being appealed. Accepting an eligible appeal revokes that sanction before recording the decision.
- Inventory inspection opens the native player or ender chest inventory with live permission checks. On Paper 1.21.4 the offline editor supports guarded native-file transfers. A custom chest plugin can supply an `EnderChestProvider`. Historical snapshots have a separate permission for copying items.
- Staff tools include targeted and bulk vanish, offline teleport, freeze by scope, a frozen-quit policy, persistent ignores, and group chat mode.
- The staff shop tracks shards and configured rewards. Reset covers StaffGen punishment and journal visibility and can call configured server integrations. Reset records remain in the audit ledger. Economy, progression, quest, and region actions require their corresponding external plugin or provider.
- Report review can open a rating for its author and teleport authorized staff to the report origin. Staff metrics include activity, idle alerts, ratings, leaderboards and optional weekly rewards.
- `/sg seen` shows live or saved presence with the original status and date format. `/sg staffonline` has its own permission and shows the original staff-list menu for players. `/sg stafflog` opens the journal category menu. `/sg record` shows active staff warnings and stars with their case IDs.

## Updating an existing installation

StaffGen preserves explicit role and GUI overrides from existing installations. To use the full source rank ladder, merge the new `roles` section into your existing `config.yml`. A saved `moderator` assignment maps to `mod` if the old role is absent and `mod` is configured. Existing StaffGen permission nodes and explicit denies still apply.

`features/team/access.yml` maps StaffGen actions to the thresholds in `gui/warden.yml`. If a previous deployment has custom menu slots or journal categories, review its overrides before replacing the bundled defaults.

The original frozen-quit default now reads `warden-tools.freeze.quit-action` and uses the configured preset. Set the action to `none` if you do not want automatic enforcement when a frozen player disconnects.

The offline editor checks for a concurrent login and refuses stale writes. It supports the Paper 1.21.4 player storage layout. On other runtimes the saved snapshot path remains available. Keep the server data and `connection.key` private.

The staff settings menu toggles editable Boolean values directly and shows counts for YAML sections. Scalar edits still pass through the same configuration validation and permission checks.

## Test coverage

The Paper 1.21.4 test fixture verified the three-warning mute, five-warning ban, appeal reversal, native online and offline item transfers, permission checks, editable staff YAML, report origin and rating, history menus and persisted staff state. The side-by-side Skript fixture matched the main menu, the four individual sanction menus, and the player check screen for titles, item slots, names, and lore.

Paper 26.3 build 273 on Java 25 passed startup, the version and reload commands, and clean shutdown. The complete runtime suite uses Paper 1.21.4. The plugin targets the 1.21 server API. SkyMine's progression and economy actions use separate integrations.

A protocol-47 client entered the Paper 1.21.4 fixture and opened the report inventory with ViaVersion 5.12.3, ViaBackwards 5.12.3, and ViaRewind 4.2.0 installed. This is the protocol used by Minecraft 1.8.9. Via plugins are separate server installs and are documented by the [ViaVersion project](https://viaversion.com/setup).
