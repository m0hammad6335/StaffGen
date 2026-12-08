# Command reference

Use /sg help in game to list the actions available to your account. The long form is /staffgen. Angle brackets mark required arguments and square brackets mark optional ones. A duration accepts units such as 15m, 2h or 7d. Type perm for a permanent sanction.

- `/sg help [command]` — `staffgen.help`
- `/sg menu` — `staffgen.menu`
- `/sg check <player>` — `staffgen.check`
- `/sg settings` — `staffgen.settings`
- `/sg access [page]` — `staffgen.access`
- `/sg management [page]` — `staffgen.management`
- `/sg rankpicker <player>` — `staffgen.rankpicker` and `staffgen.setrank`
- `/sg staffmode` — `staffgen.staffmode`
- `/sg version` — `staffgen.version`
- `/sg reload` — `staffgen.reload`
- `/sg doctor` — `staffgen.doctor`
- `/sg ban <player> <duration|perm|@preset> [public|silent] [reason]` — `staffgen.ban`
- `/sg mute <player> <duration|perm|@preset> [public|silent] [reason]` — `staffgen.mute`
- `/sg warn <player> [public|silent] <reason>` — `staffgen.warn`
- `/sg kick <player> [public|silent] <reason>` — `staffgen.kick`
- `/sg unban <player> <reason>` — `staffgen.unban`
- `/sg unmute <player> <reason>` — `staffgen.unmute`
- `/sg unwarn <case-id> <reason>` — `staffgen.unwarn`
- `/sg undo <case-id> <reason>` — `staffgen.undo`
- `/sg history <player> [page]` — `staffgen.history`
- `/sg bans [page]` — `staffgen.bans`
- `/sg mutes [page]` — `staffgen.mutes`
- `/sg punish <player>` — `staffgen.punish`
- `/sg note <player> <text>` — `staffgen.note`
- `/sg notes <player> [page]` — `staffgen.notes`
- `/sg delnote <case-id> <reason>` — `staffgen.delnote`
- `/sg report [player reason]` — `staffgen.report`. With no arguments this opens the report wizard.
- `/sg appeal <message>` — `staffgen.appeal`
- `/sg helpop <message>` — `staffgen.helpop`
- `/sg requests [page]` — `staffgen.requests`
- `/sg resolve <case-id> <resolution>` — `staffgen.resolve`
- `/sg star <staff> <reason>` — `staffgen.star`
- `/sg unstar <case-id> <reason>` — `staffgen.unstar`
- `/sg staffwarn <staff> <reason>` — `staffgen.staffwarn`
- `/sg unstaffwarn <case-id> <reason>` — `staffgen.unstaffwarn`
- `/sg record <player> [page]` — `staffgen.record`
- `/sg setrank <player> <role|none>` — `staffgen.setrank`
- `/sg promote <player>` — `staffgen.promote`
- `/sg demote <player>` — `staffgen.demote`
- `/sg profile [player]` — `staffgen.profile`
- `/sg stafflist [page]` — `staffgen.stafflist`
- `/sg staffonline [page]` — `staffgen.staffonline`
- `/sg seen <player>` — `staffgen.seen`
- `/sg stats [player]` — `staffgen.stats`
- `/sg top` — `staffgen.top`
- `/sg announce <message>` — `staffgen.announce`
- `/sg pin [message|clear]` — `staffgen.pin`
- `/sg duty` — `staffgen.duty`
- `/sg vanish` — `staffgen.vanish`
- `/sg tp <player>` — `staffgen.tp`
- `/sg tphere <player>` — `staffgen.tphere`
- `/sg rtp` — `staffgen.rtp`
- `/sg freeze <player> [reason]` — `staffgen.freeze`
- `/sg unfreeze <player> [reason]` — `staffgen.unfreeze`
- `/sg invsee <player>` — `staffgen.invsee`
- `/sg endersee <player>` — `staffgen.endersee`
- `/sg inspect <player>` — `staffgen.inspect`
- `/sg staffchat [message]` — `staffgen.staffchat`
- `/sg msg <player> <message>` — `staffgen.msg`
- `/sg reply <message>` — `staffgen.reply`
- `/sg ignore <player>` — `staffgen.ignore`
- `/sg group <operation> [arguments]` — `staffgen.group`
- `/sg chatlock` — `staffgen.chatlock`
- `/sg slowchat <seconds>` — `staffgen.slowchat`
- `/sg clearchat` — `staffgen.clearchat`
- `/sg broadcast <message>` — `staffgen.broadcast`
- `/sg logs [YYYY-MM-DD]` — `staffgen.logs`
- `/sg logmenu` — `staffgen.logmenu` and `staffgen.logs`
- `/sg spy` — `staffgen.spy`
- `/sg cmdspy` — `staffgen.cmdspy`
- `/sg alts <player>` — `staffgen.alts`
- `/sg cps <player>` — `staffgen.cps`
- `/sg reach <player>` — `staffgen.reach`


## Inventory history

`/invhistory <player> [YYYY-MM-DD] [page]` also works as `/sg invhistory` and `/winvlog`. Grant `staffgen.invhistory` to reviewers. The default view groups snapshots by UTC day. Select a snapshot to see the inventory, armor, offhand and recorded ender chest. Retention, capture events and interval are in `features/invhistory/config.yml`. Titles and buttons are in `features/invhistory/gui.yml`.

`cmd/commands.yml` maps subcommand aliases to existing actions. The underlying permission and disabled-action rules also apply to aliases. Public command text, chat layouts and inventory labels accept YAML templates. Supported styles include hex colors (for example `<#800020>`), bold, italic, underlined, strikethrough and legacy ampersand codes.

## Reports and management

The report wizard asks for a category and the information it needs, then shows a preview. Set category names, materials and submission permissions in `features/report/config.yml`. Staff open `/sg requests` to see pending requests and can cycle through the other statuses. Reviewers with `staffgen.resolve` can set a status. Right click a status to include a note. StaffGen saves each status change with its reviewer and retains the history.

The Settings menu lists configuration files and offers a reload to users with `staffgen.reload`. The Access menu shows the current YAML role grants. Change role grants in `config.yml` or add per-player permissions through the server's permission manager.
