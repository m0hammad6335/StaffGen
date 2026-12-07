# WardenMC staff parity audit

This records the baseline before the implementation pass. See [the implementation and migration notes](wardenmc-implementation.md) for the behaviors added after this audit.

## Baseline and evidence

The source is WardenMC v2.2 in the sibling workspace directory. The StaffGen implementation is commit `ad007d9`, version `1.0-beta`. This audit covers the staff workflow. It also checks calls into shared WardenMC code where those calls affect staff behavior.

- **Source inventory:** All 66 command declarations from `staff.sk`, `staffx.sk`, `staffplus.sk`, `staffgui.sk`, `staffstar.sk`, `invlog.sk` and the staff alert in `tweaks.sk`. The table also covers root subcommands and features activated by events rather than commands.
- **Configuration inventory:** The original defines 29 staff menus, 15 rank IDs, 73 access thresholds and 27 sanction presets. StaffGen YAML contains all 29 menu IDs. All 27 sanction preset definitions match field for field after removing comments and normalizing indentation. Definitions without Java handlers are recorded separately.
- **Runtime baseline:** Paper 1.21.4 build 138, Java 21, Skript 2.16.2. The comparison server has separate test worlds. WardenMC logged an unavailable skills event in the fixture. The staff commands still loaded. Previous standalone StaffGen tests covered report creation and review, the freeze notice and private chat, Staff Mode inventory restoration, and YAML and SQLite persistence.
- **Scope of the results:** A command with a counterpart can still have different arguments, permissions, side effects, text, sounds or storage. The source review below covers every command declaration. The live comparison samples entry points. It does not exhaust every click, combination of privileges, database or server version.

## Commands declared by the source

### Sanctions, checks and journals

| Skript command | StaffGen command | Confirmed source differences |
| --- | --- | --- |
| `/wban` | `/sg ban` | Original accepts bare preset tokens and searches its preset timings. StaffGen uses `@preset` or a duration with a reason. Original has separate ban screens, announcement templates and a configurable escalation and protection policy. |
| `/wmute` | `/sg mute` | Same syntax changes as ban. Original has a mute status message, per-flow chat and command rules, and source-specific expiry notifications. StaffGen uses its configured mute command restrictions and shared templates. |
| `/wwarn` | `/sg warn` | Both have preset and custom reasons. Original defaults to a mute at three active warnings and a ban at five. StaffGen records warnings through its shared sanction flow without that escalation. |
| `/wkick` | `/sg kick` | Both require an online target when executing the kick. Display and kick-screen templates differ. |
| `/wunban` | `/sg unban` | StaffGen requires a reason. A player sender cannot revoke an offline target; console can. |
| `/wunmute` | `/sg unmute` | Same reason requirement and offline protection difference. |
| `/wunwarn` | `/sg unwarn` | Original starts with a player and may take a warning ID. StaffGen requires a case UUID and reason. |
| `/wbans` | `/sg bans` | Both list active bans. StaffGen uses a page argument and a distinct active case view; original has target and list workflows. |
| `/wmutes` | `/sg mutes` | Both list active mutes, with the same argument differences as bans. |
| `/walt` | `/sg alts` | Original uses historical address associations and banned-alt handling. StaffGen compares current online addresses only, behind an opt-in setting. |
| `/wcheck` | `/sg check` | Same menu shape. IP and alt fields are placeholders in StaffGen; reset has no handler; journal buttons use a shared permission. |
| `/wchats` | `/sg logmenu` or Check → Chats | StaffGen has no equivalent direct category command. Capture is optional and disabled by default. |
| `/wcommands` | `/sg logmenu` or Check → Commands | StaffGen records command roots only, excludes credential commands and has no direct category equivalent. |
| `/wlogins` | `/sg logmenu` or Check → Logins | StaffGen defaults to no login capture. From the menu it supports a target and ISO date. |

### Communications, movement and player management

| Skript command | StaffGen command | Confirmed source differences |
| --- | --- | --- |
| `/wstaffchat` | `/sg staffchat` | One-off and toggle both exist. StaffGen uses configured local role names and permissions, which can produce different rank labels and recipients. |
| `/wmsg` | `/sg msg` | Both have a private reply chain. StaffGen tracks it in the current session and requires an online visible recipient. |
| `/wr` | `/sg reply` | Original and StaffGen parse the reply text through different session stores and use different command names. |
| `/wignore` | `/sg ignore` | StaffGen toggles a visible online player in memory. It does not reproduce the original saved ignore preferences. |
| `/wspy` | `/sg spy` | StaffGen requires the feature to be enabled and only observes supported StaffGen private messages. |
| `/wcmdspy` | `/sg cmdspy` | StaffGen requires opt-in and limits observation to sanitized command roots. |
| `/wgroupchat` | `/sg group` | StaffGen exposes temporary channels with create, join, invite, kick, leave, disband, list and say. Membership, shortcuts, toggle behavior and messages differ from the original group flow. |
| `/wvanish` | `/sg vanish` | StaffGen toggles the sender's session visibility. The original also supports target and bulk operations, level rules, actionbar, integrations and world interaction effects. |
| `/wtp` | `/sg tp` | StaffGen teleports the sender to a visible online target. The original also supports player-to-player and saved offline destinations. |
| `/wtphere` | `/sg tphere` | Both bring an online target to the sender. StaffGen uses its own target protection and audit messages. |
| `/wfreeze` | `/sg freeze` | Single-target freeze, notice and private chat are implemented. Original supports all, world and region. StaffGen persists the freeze in the case ledger. Quit-ban is a separate opt-in. |
| `/wunfreeze` | `/sg unfreeze` | StaffGen reverses one active freeze at a time; original supports matching bulk operations. |
| `/winvsee` | `/sg invsee` | StaffGen shows a read-only copy. Original can edit both live and offline data for authorized recipients. StaffGen offline viewing needs an opted-in snapshot. |
| `/wendersee` | `/sg endersee` | StaffGen uses native chest size or an external provider and shows a read-only copy. Original custom chest data has no built-in adapter in StaffGen. |
| `/wclearchat` | `/sg clearchat` | Both clear the visible chat by sending lines. Scope, messages and permission defaults differ. |
| `/wchatlock` | `/sg chatlock` | Both toggle public chat; bypass permission and state/feedback differ. |
| `/wslowchat` | `/sg slowchat` | Both rate-limit normal chat; StaffGen uses numeric seconds and in-memory state. |
| `/wbroadcast` | `/sg broadcast` | Both send public chat. StaffGen uses its own prefix and plain input rules. |
| `/wstaffonline` | `/sg staffonline` alias | Both open the Staff List GUI in game. Original gives a separate console list with rank and location. StaffGen's console alias uses the common online names list. |
| `/wstafflist` | `/sg stafflist` | Both open staff heads. StaffGen requires StaffGen rank grants and cannot teleport to an offline member's last location. |
| `/wseen` | `/sg seen` alias | Original reports last seen and location in chat. StaffGen opens a profile; it does not implement the same response. |
| `/helpop` | `/sg helpop` | Original sends an alert and journal entry. StaffGen creates a durable request and notifies eligible staff. |
| `/wnote` | `/sg note`, `/sg notes`, `/sg delnote` | Original combines viewing, tags, creation and deletion. StaffGen separates actions and uses UUIDs for deletions. |
| `/wappeal` | `/sg appeal` | Original requires an active mute or warning and has a daily limit. StaffGen accepts a general appeal under a cooldown. |
| `/wappeals` | `/sg requests` and `/sg resolve` | Original has a dedicated accept/deny flow that can revoke a sanction and notify an offline player later. StaffGen's generic status changes do not revoke the sanction or queue that offline notification. |
| `/wwarnstaff` | `/sg staffwarn` | StaffGen records internal warnings; original also applies shards deductions and staff-specific notifications. |
| `/wstafflog` | `/sg logs`, `/sg logmenu` | Original supports more staff log categories and filtering modes. StaffGen's journal groups audit actions plus optional chat, login and command records. |
| `/wmstaff` | `/sg menu`, `/sg help` | Original opens a GUI with no argument for staff; bare `/sg` lists permitted subcommands. Root branches are audited below. |

### Staff tools, rank and support workflows

| Skript command | StaffGen command | Confirmed source differences |
| --- | --- | --- |
| `/wstaffmode` | `/sg staffmode` | Both use a configured hotbar and restore the original inventory. Native capability details, bypass rules and task actions differ. |
| `/wrtp` | `/sg rtp` | Both pick an online player. StaffGen filters through visible sessions and rank protection; original has its own exemptions and messaging. |
| `/winspect` | `/sg inspect` | Storage and hotbar layout are implemented. Money and alt fields are placeholders. Inventory item clicks cannot open editable views. |
| `/wcps` | `/sg cps`, `/sg reach` | Original samples and presents several measurements in one flow. StaffGen separates two measurements, behind an opt-in setting, and uses different feedback. |
| `/wpunish` | `/sg punish` | Original presents usable sanction presets and supports evidence. StaffGen first offers sanction types, then presets, with no evidence workflow. |
| `/whistory` | `/sg history` | Both offer sanction history by kind. StaffGen uses its ledger and separate chat pagination, and omits the original click actions. |
| `/wundo` | `/sg undo` | Original can find the newest active sanction by player and has actor ownership policy. StaffGen takes a case UUID and reason and checks the corresponding reversal permission. |
| `/wsstats` | `/sg stats` | StaffGen counts selected recorded actions over a number of days. Original includes ranges, ratings, playtime, report and appeal stats, and a weekly chart. |
| `/wstop` | `/sg top` | StaffGen has a single ranking by recorded actions. Original supports time, reports and ratings categories. |
| `/wsannounce` | `/sg announce` | StaffGen sends one staff announcement workflow. Original supports announcement channels and modes. |
| `/wspin` | `/sg pin` | Both keep a pin and show it on join. Original formatting and per-mode options are not reproduced. |
| `/wpromote` | `/sg promote` | Original uses a configurable LuckPerms track with special ranks excluded, hooks and announcements. StaffGen moves through its local configured rank ladder. |
| `/wdemote` | `/sg demote` | Same track and integration differences as promote. |
| `/wsetrank` | `/sg setrank`, `/sg rankpicker` | StaffGen stores ranks internally and supports externally granted nodes. It does not edit LuckPerms memberships, prefixes or OP status. |
| `/wprofile` | `/sg profile` | Same menu structure. In Skript viewing another player's profile requires management. StaffGen only requires profile and visibility. Some counters and time fields differ. |
| `/wmanagment` | `/sg management` | Both show staff and management shortcuts. Original also has shard controls and a different rank filtering policy. |
| `/wreports` | `/sg requests` | Both have a queue and editable review states. StaffGen combines reports, help requests and appeals. Original stores and offers teleport to the report origin and restricts categories by rank. |
| `/report` | `/sg report` | Matching first category screen and a comparable type, prompt and confirmation wizard. StaffGen accepts direct reports as an extra path, stores UUIDs and applies one daily submission quota. |
| `/wunwarnstaff` | `/sg unstaffwarn` | Original accepts a staff name and entry selector. StaffGen takes a case UUID and required reason. |
| `/wstarstaff` | `/sg star` | Both record recognition. Original has its own outgoing staff messages and editable access. |
| `/wunstarstaff` | `/sg unstar` | Original accepts staff name and entry selector; StaffGen uses UUID and reason. |
| `/wstaffrecord` | `/sg record` | Both show internal records. StaffGen includes its ledger entries with different pagination and labels. |
| `/winvlog` | `/sg invhistory`, `/invhistory` | Both support dated snapshots with inventory and ender chest. Original has a privileged copy operation; StaffGen history is read-only and uses separate UTC snapshot files. |
| `/walert` | No direct counterpart | Original sends a public title and chat alert. `/sg broadcast` sends chat, while `/sg announce` targets staff. |

### Root branches and aliases

| Original branch or shortcut | Result in StaffGen |
| --- | --- |
| Empty root, `help`, `reload` | StaffGen splits Menu and Help. Reload validates the replacement settings for StaffGen only; changing storage requires restart. |
| `setup-lp`, `setuplp` | No automatic LuckPerms groups or track setup. |
| `config <path> [value]` and `settings` | Settings shows file paths and reload. There is no live YAML editor or general config-path command. |
| `shard`, `shards` | No reward shop, balance, grant or withdrawal. |
| `rank`, `setrank`, `promote`, `demote` | Same broad workflows. `rank` is not a shipped subcommand alias. |
| `reset` | No SkyMine progression, balance, quests, punishment or log reset workflow. |
| `access`, `perms`, `permissions` | `/sg access` reads local grants. In-game editing, menus of permission overrides and the two other aliases are absent. |
| `v`, `sm`, `mode`, `p`, `hist` | Canonical equivalents exist. These aliases are not shipped; administrators can add them to `cmd/commands.yml`. |
| `alt`, `seen`, `notes` | StaffGen recognizes these labels. Their output or argument behavior differs as listed above. |
| Other standalone Skript aliases | StaffGen uses the `/sg` namespace. Only the aliases listed in its own YAML and the inventory history roots in `plugin.yml` are bundled. |

## Menu and click coverage

The names here are source configuration IDs. An ID in YAML does not prove that the matching clicks and permissions are implemented.

| Menu IDs | StaffGen behavior and gaps |
| --- | --- |
| `main` | Original grid and buttons. Reset and Shards are locked. Settings, Access, Staff Logs, Undo and notes route to StaffGen-specific flows. |
| `presets`, `mode` | Implemented for sanctions, including custom text and silent/public choices. All 27 source preset IDs exist. Preset permissions and manual command parsing differ. |
| `active`, `hist` | Active lists and history views exist. History entries do not implement every original action, including direct revocation or detail navigation. |
| `check`, `logview` | Check and target journal views implemented. Reset has no handler. IP and historical alts are not populated. Journal categories and permission partitions differ. |
| `warnstaff` | GUI definition exists. StaffGen uses the main target and reason prompts instead of the original staff picker. |
| `management`, `panel`, `profile`, `ranks`, `stafflist` | Core screens implemented. The original offline teleport, staff shards, filters, full stats and rank operations through LuckPerms are absent or differ. |
| `reports`, `report` | Queue, detail, status and right-click note implemented. Teleport to report creation location and category-specific view permissions are absent. |
| `reset`, `shards` | Templates exist without runtime workflows. |
| `logcats`, `logs` | Category picker and per-target journal implemented. The original general filtered log GUI is not used as a separate dedicated StaffGen screen. |
| `rp-cats`, `rp-types`, `rp-confirm` | Category and type selection, private prompts and preview are implemented. Persisted category, location and submission rules differ. |
| `inspect`, `punish` | Main player inspector and sanction menus exist. Inspector data and clicks differ; punishment evidence is absent. |
| `frozen` | Notice, private chat and help shortcut implemented. The help shortcut creates a StaffGen request. |
| `review` | Configured layout exists without the original post-report rating flow. |
| `access`, `accmenus`, `accbtns` | Access has a read-only role grant list. The original two drill-down editing screens are unused. |

Inventory history has its own source YAML and views. StaffGen implements day selection, timeline, inventory and chest browsing. The original copy shortcut, serialized item format, and in-game item transfer are distinct.

## Access, data and event behavior

| Area | Finding |
| --- | --- |
| Rank ladder | WardenMC defines tester and builder as special non-staff ranks, then jr-helper through owner as 13 staff ranks. StaffGen enables two local roles by default, helper and moderator. The 15 names and 73 thresholds in its presentation YAML are not the runtime access model. |
| Action precedence | WardenMC grants the rank threshold first and can grant individual nodes or wildcard access. StaffGen applies disabled actions, then explicit Bukkit permission overrides, then local role grants. A negative explicit override can have a different outcome. |
| Staff-target protection | With protection enabled, the original usually requires staff to outrank another staff target and uses saved offline rank. StaffGen rejects higher-rank or protected targets, allows some same-rank actions, and restricts most offline sanctions to console. Rank writes separately use strict hierarchy. |
| Sensitive views | WardenMC separates access to management profiles, chats, commands, logins, IPs, historical alts and report categories. StaffGen uses broader permissions for profiles, journals and requests. Restrict its grants when migrating a server that used these source partitions. |
| Punishment lifecycle | Both keep sanctions in persistent data and enforce bans and mutes. The original includes richer kick/ban screens, mute reminders, repeat-specific handling and administrative notifications. Ledger UUIDs and immutable reversal records replace editable numbered YAML records. |
| Staff session events | Original monitors AFK staff, weekly rankings and rewards, review prompts, login notifications and vanish side effects. StaffGen has snapshot capture, freeze state, Staff Mode recovery, action counts and optional journals. AFK staff reporting, rating prompts and weekly rewards are absent. |
| Cross-script calls | Shared WardenMC menus, config editing, tab visibility, LuckPerms, economy, skill and progression resets, and the custom chest serializer affect behavior. StaffGen ports the staff functionality to Bukkit APIs, local menus, optional external providers and server-side permission configuration. Global command hiding, anti-dupe UID tracking, and SkyMine item systems remain separate original modules. |
| Data migration | The case importer handles sanctions, reversals, ranks, notes, staff warnings, stars, reports and appeals. Activity, historical IPs, snapshot formats, ratings, shards, weekly stats and external integration state do not follow from a case import. |
| Server range | The runtime comparison is on Paper 1.21.4. The build descriptor uses the modern Spigot API. The audit does not establish native version compatibility across 1.8.9–26.3. |

## Live comparison results

The expanded test sent 30 pairs of commands as an owner. In 23 pairs, both commands opened an inventory. Among those, 19 pairs had the same inventory size and 18 had the same title text. Those numbers do not include color or button equality. A separate set of four command pairs used an unranked player. The WardenMC global command filter blocked several commands before StaffGen could receive them, so the shared fixture cannot establish StaffGen's own guest permission behavior.

| Commands tested | Observed outcome |
| --- | --- |
| Staff main menu | 54 slots and the same title text. Reset and Shards are TNT and amethyst in the source, locked dye icons in StaffGen. Some labels and tooltips differ. |
| Ban, mute, warn and kick preset screens | All four pairs opened matching 36-slot layouts with the same title text, button labels and materials. Some name style components differed. |
| Punish | Both opened 54 slots with the same title text. The original opened the list of available punishments directly. StaffGen opened a category menu. |
| Active bans and mutes | The empty screens matched for title, size and displayed items in this fixture. |
| Inspect | 54 slots, matching title text and item positions. The inspected head and some tooltips differed. |
| Profile | 36 slots, matching title text and item positions. Rank color in the saved fixture configuration and profile tooltips differed. |
| Check | 54 slots and matching title text. Reset is disabled in StaffGen, and button styling and tooltips differ. |
| Staff List and Staff Online | Both pairs opened matching 54-slot layouts. Rank name styles and tooltips differed. |
| Management | 54 slots and matching title text. Original showed an Add Staff button at slot 49. |
| Report wizard entry | The category screen matched for size, title, button positions, materials, names and the styles compared. |
| Staff report queue | Both opened 54 slots. The original default filter was Open; StaffGen displayed Pending. |
| Ban history | The empty 54-slot history screens matched for title and displayed items. |
| Chat logs, login logs and staff logs | Direct login opened a 54-slot target timeline in Skript. StaffGen log menu opens a 36-slot category picker, while `/sg logs` responds in chat. The chat-log probe triggered the client chat-disabled response on the Skript side and does not establish chat-log parity. |
| Inventory history | Both opened 54 slots and matched title text. Date entries depended on the fixture data and the navigation and decorations differed. |
| Inventory viewing | The source opened 36 slots; StaffGen opened 45 on this player target. Titles differed. |
| Ender chest viewing | The source opened a 54-slot custom chest page. StaffGen opened a 27-slot vanilla chest, as requested for the standalone default. |
| Staff chat | Sender and message text matched. The comparison instance's retained StaffGen YAML used an earlier owner gradient. Two visible rank glyph colors differed in that run. The current bundled template contains the five source rank colors. |
| Player message | Sender-side text and visible RGB colors matched in the sample after normalizing named white and hex white. |
| Seen | Original returned a last-seen line in chat. StaffGen opened a profile. |
| Staff record and Help | Both used chat, with different wording and output structure. |
| Access | Title and size matched. The source exposed its editing controls, which StaffGen's read-only list lacks. |
| Settings | Original opened the 54-slot YAML editor. StaffGen opened its 45-slot file reference menu. |

### Standalone permission checks

The same build was also tested on a separate Paper server without WardenMC, using shipped StaffGen role grants.

| Account state | Observed outcome |
| --- | --- |
| No rank | Staff menu denied. Public report form opened. |
| Helper | Staff menu and another player's profile opened. Management and logs were denied. The other-player profile confirms a divergence from the original's management-only rule. |
| Moderator | Punish opened. Direct ban and inspect were denied with the bundled role. |

## Fix order

1. Match the management-only profile rule, rank hierarchy, and separate access to journals and sensitive report categories.
2. Match moderation arguments, actor-based undo, appeal accept/revoke, and per-sanction messages and status screens.
3. Decide server-independent behavior for editable inventories, offline storage, Reset, Shards and integrations before reproducing those menus.
4. Repeat live checks for each configured rank boundary, against an equal-rank and a higher-rank target, with online and offline players. Capture menu clicks, tooltips, chat formatting, notifications and resulting data.

## Permission map

Every WardenMC staff access key below is from the source configuration. The nearest StaffGen action is a migration reference, not a claim that the original threshold or permission semantics were ported. Bundled StaffGen roles are shown before any server-level grants, denies or customization. The “No default grant” value includes actions administrators can grant explicitly.

| WardenMC access key | Source minimum rank | Nearest StaffGen permission | Bundled roles | Difference |
| --- | --- | --- | --- | --- |
| `notify` | `jr-helper` | — | — | Several action-specific recipients; no general notification node. |
| `menu` | `jr-helper` | `staffgen.menu` | helper, moderator |  |
| `staffchat` | `jr-helper` | `staffgen.staffchat` | helper, moderator |  |
| `staffonline` | `jr-helper` | `staffgen.stafflist` | helper, moderator | Shared Staff List action. |
| `stafflist` | `jr-helper` | `staffgen.stafflist` | helper, moderator |  |
| `profile` | `jr-helper` | `staffgen.profile` | helper, moderator |  |
| `warn` | `jr-helper` | `staffgen.warn` | helper, moderator |  |
| `check` | `jr-helper` | `staffgen.check` | No default grant |  |
| `reports` | `jr-helper` | `staffgen.requests` | helper, moderator |  |
| `mutes` | `jr-helper` | `staffgen.mutes` | No default grant |  |
| `chats` | `admin` | `staffgen.logs` | No default grant | Shared journal gate. |
| `seen` | `jr-helper` | `staffgen.profile` | helper, moderator | Profile alias rather than a last-seen result. |
| `mute` | `helper` | `staffgen.mute` | moderator |  |
| `unmute` | `helper` | `staffgen.unmute` | moderator |  |
| `kick` | `helper` | `staffgen.kick` | moderator |  |
| `commands` | `admin` | `staffgen.logs` | No default grant | Shared journal gate. |
| `logins` | `helper` | `staffgen.logs` | No default grant | Shared journal gate. |
| `notes` | `helper` | `staffgen.notes` | moderator |  |
| `tp` | `sr-helper` | `staffgen.tp` | No default grant |  |
| `vanish` | `sr-helper` | `staffgen.vanish` | No default grant |  |
| `alt` | `sr-helper` | `staffgen.alts` | No default grant |  |
| `freeze` | `sr-helper` | `staffgen.freeze` | moderator |  |
| `ban` | `jr-mod` | `staffgen.ban` | No default grant |  |
| `bans` | `jr-mod` | `staffgen.bans` | No default grant |  |
| `clearchat` | `jr-mod` | `staffgen.clearchat` | No default grant |  |
| `chatlock` | `jr-mod` | `staffgen.chatlock` | No default grant |  |
| `slowchat` | `jr-mod` | `staffgen.slowchat` | No default grant |  |
| `invsee` | `admin` | `staffgen.invsee` | No default grant |  |
| `endersee` | `admin` | `staffgen.endersee` | No default grant |  |
| `tphere` | `mod` | `staffgen.tphere` | No default grant |  |
| `unban` | `mod` | `staffgen.unban` | No default grant |  |
| `unwarn` | `mod` | `staffgen.unwarn` | No default grant |  |
| `spy` | `mod` | `staffgen.spy` | No default grant |  |
| `broadcast` | `mod` | `staffgen.broadcast` | No default grant |  |
| `freeze-all` | `mod` | — | — | Single target only. |
| `stafflog` | `mod` | `staffgen.logs` | No default grant | Shared journal gate. |
| `warnstaff` | `sr-mod` | `staffgen.staffwarn` | No default grant |  |
| `check-ip` | `sr-mod` | — | — | The field is not populated. |
| `appeals` | `sr-mod` | `staffgen.requests` | helper, moderator | Shared request queue; automatic sanction reversal absent. |
| `management` | `jr-admin` | `staffgen.management` | No default grant |  |
| `add-staff` | `jr-admin` | `staffgen.setrank` | No default grant |  |
| `promote` | `jr-admin` | `staffgen.promote` | No default grant |  |
| `demote` | `jr-admin` | `staffgen.demote` | No default grant |  |
| `invsee-edit` | `admin` | — | — | All StaffGen inspection is read-only. |
| `invlog` | `admin` | `staffgen.invhistory` | No default grant |  |
| `invlog-copy` | `manager` | — | — | Snapshots are read-only. |
| `reset` | `admin` | — | — | SkyMine reset workflow absent. |
| `shards` | `admin` | — | — | Staff reward economy absent. |
| `reports-store` | `jr-admin` | — | — | No separate review gate. |
| `reports-bug` | `jr-admin` | — | — | No separate review gate. |
| `reports-staff` | `manager` | — | — | No separate review gate. |
| `cmdspy` | `admin` | `staffgen.cmdspy` | No default grant |  |
| `privatespy` | `jr-helper` | `staffgen.spy` | No default grant | Limited to the supported StaffGen private-message flow. |
| `alert` | `jr-admin` | — | — | No equivalent public title alert. |
| `settings` | `manager` | `staffgen.settings` | No default grant |  |
| `setup-lp` | `manager` | — | — | No automatic provisioning. |
| `access-edit` | `manager` | `staffgen.access` | No default grant | Read-only access view. |
| `staffmode` | `sr-helper` | `staffgen.staffmode` | No default grant |  |
| `vanish-see` | `jr-helper` | `staffgen.vanish.see` | No default grant | No source-style rank ceiling for observers. |
| `vanish-others` | `mod` | — | — | Only the sender can toggle. |
| `inspect` | `sr-helper` | `staffgen.inspect` | No default grant |  |
| `anticheat-alerts` | `helper` | — | — | No anti-cheat integration for this alert. |
| `anticheat-bypass` | `manager` | — | — | No corresponding integration. |
| `punish` | `jr-helper` | `staffgen.punish` | moderator |  |
| `history` | `helper` | `staffgen.history` | moderator |  |
| `stats` | `jr-helper` | `staffgen.stats` | No default grant |  |
| `stats-others` | `jr-admin` | `staffgen.stats` | No default grant | Same permission as self stats. |
| `top` | `jr-helper` | `staffgen.top` | No default grant |  |
| `afk-alerts` | `jr-admin` | — | — | Staff activity alerts absent. |
| `review-alerts` | `jr-admin` | — | — | Staff review system absent. |
| `notes-delete` | `sr-mod` | `staffgen.delnote` | No default grant |  |
| `announce` | `jr-admin` | `staffgen.announce` | No default grant |  |
| `alt-bypass` | `manager` | — | — | Historical alt interception absent. |
