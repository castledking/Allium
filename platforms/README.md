# Allium native platforms

The Fabric (`1.14`, `1.20.1`, `1.21.11`, `26.1–26.4`) and NeoForge (`1.20.2`, `1.21.11`, `26.1–26.4`) adapters run a shared portable + Brigadier essentials command suite on dedicated servers. Player commands work out of the box, while admin/staff actions and targeting other players use vanilla gamemaster permission (level 2). Allium's commands register under `allium:<name>` and expose bare aliases when the label is free. The Bukkit plugin has separate Paper and Legacy artifacts.

## Native Fabric & NeoForge commands

On 26.x, the native JAR includes [Voting](../addons/voting/README.md). Set `addons.enabled.voting` to true in `plugins/Allium/config.yml`, restart, then configure `addons/Voting/config.yml`. The listener stays off until Voting is enabled there.


The mod JAR stays in `mods/`, while all configuration, language files, text pages, and persisted data live under `<serverRoot>/plugins/Allium/` (matching the Bukkit/Paper layout). On first start, Allium extracts bundled default `config.yml`, `lang/en_US.yml`, `lang/es_ES.yml`, `modules/worth.yml`, `modules/rtp.yml`, and `modules/hide.yml` into `plugins/Allium/`, and the text pages `info.txt`, `rules.txt`, `motd.txt`, `custom.txt` and `broadcasts.txt` into `plugins/Allium/customtext/`, without overwriting user edits; reload them anytime with `/allium reload` (gamemaster).

- **Homes** (`homes/<uuid>.properties`): `/sethome [name]`, `/home [name]`, `/delhome [name]`, `/homes`, and `/renamehome <old> <new>`. Omitting the name uses `home`. Players start with 1 slot; gamemasters get up to 1,000 slots.
- **Warps** (`warps.properties`): `/setwarp <name>` (gamemaster), `/warp [name]`, `/delwarp <name>` (gamemaster), and `/warps` with tab completion.
- **Spawn** (`spawn.properties`): `/setspawn` (gamemaster) and `/spawn [player]` (falls back to the overworld spawn when unset).
- **Teleportation**: `/tpa <player>`, `/tpahere <player>`, `/tpaccept`, `/tpdeny`, `/tpacancel` (60s expiry, fuzzy online-player lookup), `/tphere <player>` (gamemaster), `/back` (automatically records previous location on `/home`, `/warp`, `/spawn`, `/tpa`, `/tpahere`, `/tphere`, and `/back`), plus persisted `/tptoggle [on|off]` and `/tpauto [on|off]` in `settings.properties`. Vanilla `/tp` and `/teleport` also accept unique or ranked partial player names and close typos in their player-to-entity forms. Vanilla selectors, coordinate forms, and operator checks still apply. Successful teleports use the `teleport.*` entries in the Allium language file.
- **Staff teleports & worlds (gamemaster)**: `/tpo <player> [target]` and `/tpohere <player>` move players whatever their `/tptoggle` says; `/tpall [player]` brings every other online player to you or to the named player; `/tpaall [player]` sends every other player who accepts requests a teleport-here request (auto-accepting players come at once; vanished players, players with requests off and players ignoring the anchor are skipped). `/world` lists the loaded worlds, and `/world <world> [player]` sends you or a player to a safe spot at that world's spawn: the vanilla spawn in the overworld, otherwise the nearest safe column within 16 blocks of the world's spawn column (the End searches around its main island at 0, 0). World names accept ids, their paths and the Bukkit names (`world`, `world_nether`, `nether`, `end`). `/tpoffline <player>` (`/otp`, `/offlinetp`, `/tpoff`) goes to where an offline player last logged out (Allium saves it on every quit), or to the player if they are online. `/warpinfo <name>` shows a warp's world, coordinates, yaw and pitch. All of these record `/back`.
- **Messaging & ignores** (`settings.properties`, `ignores/<uuid>.properties`): `/pm` / `/m` / `allium:msg <player> <message>`, `/reply` (`/r`), `/rtoggle` (`/replytoggle`), `/msgtoggle [on|off]`, `/ignore <player>`, `/unignore <player>`, and `/ignorelist`.
- **Settings & social spy** (`settings.properties`, `message-sounds.properties`): `/toggles` (`/settings`) lists teleport requests, private messages, incoming payments, PvP and timed broadcasts with a clickable `[On]`/`[Off]` switch each. `/toggle <setting> [on|off]` runs that setting's own command (`/tptoggle`, `/msgtoggle`, `/paytoggle`, `/pvp`). `/toggle broadcast off` skips the timed broadcasts for you and `/toggle broadcast on` brings them back; `preferences.defaults.receive-broadcasts` is the default for players who never chose. `/messagesounds` (`/msounds`, `/mfx`) shows your message sound volume; `volume <0-1>` sets it, `toggle` mutes it or brings back your last volume (or the server default), and `reset` follows `sounds.messages.fallback-volume` again. Your volume replaces the fallback for every Allium message sound you hear. `/socialspy [on|off]` (gamemaster) shows you private messages between other players as `messaging.socialspy.message`.
- **Chat channels, staff chat & Discord relay** (`channels.properties`, `config.yml`): `/channel [global|local|staff]` (`/ch`), `/g [message]` (`/global`, `/shout`), `/l [message]` (`/local`), `/a [message]` (`/ac`, `/amsg`, `/staffchat`, gamemaster), and `/me <action>` (`/action`). Live chat interception runs on Fabric `1.20.1`/`1.21.11`/`26.x` (`fabric-message-api-v1`) and NeoForge `1.20.2`/`1.21.11`/`26.x` (`ServerChatEvent`) with `#staff`, `>global`, and `?question` shortcuts, local chat radius, mute enforcement, and ignore filtering. `<prefix>` and `<suffix>` tags in Allium's formats use the sender's current LuckPerms metadata when installed. Configuring `discord.channels.{chat,staff,moderation,notes,reports}.webhook` in `plugins/Allium/config.yml` relays global chat, staff chat, join/quit notices, moderation actions, staff notes, and player reports asynchronously to Discord webhooks.
- **Moderation** (`moderation.properties`, `warnings/<uuid>.properties`, `notes/<uuid>.properties`): `/mute <player> [duration] [reason]`, `/unmute <player>`, `/setjail <name>`, `/deljail <name>`, `/jails`, `/jail <player> <jail> [duration] [reason]`, `/unjail <player>` (restores saved return location), `/jailedplayers`, `/togglejail <player> [jail] [time]` (`/tjail`: releases a jailed player, or jails them in the named jail or the only one; naming another jail moves them, keeping their return spot), `/warn <player> <reason>`, `/warnings [player]`, `/notes <player> [text]`, `/unnote <player> <id>`, `/freeze <player>`, `/kickall [reason]`, `/vanish` (`/v`, hides from `/list`, `/near`, `/tpa`, and `/pm`), `/report <player> <reason>`, and `/helpop <message>`.
- **Bans (gamemaster, every adapter including Fabric 1.14)**: bans go on the server's own `banned-players.json` and `banned-ips.json`, so the server refuses the login itself and vanilla's `/pardon`, `/pardon-ip` and `/banlist` see them. `/tempban <player> <duration> [reason]`, `/unban <player>`, `/ipban <player|address> [reason]` (`/banip`), `/tempbanip <player|address> <duration> [reason]` and `/unbanip <player|address>` (`/pardonip`); vanilla keeps the bare `/ban`, `/banlist` and `/pardon`, so Allium's forms are `/allium:ban <player> [reason]` and `/allium:banlist` (player and IP bans with time left, source and reason). Durations read like `/mute`'s (`30m`, `2h`, `7d`, `perm`). Players already online are kicked with the reason and duration; an IP ban kicks everyone on that address and is refused when it would lock out the operator issuing it. Offline players can be banned once Allium has seen them. Fabric 1.14 has no ban commands.
- **Player info, mail, AFK & nicknames** (`players.properties`, `mail/<uuid>.properties`): `/mail [read|send|sendall|clear]` (up to 50 messages per mailbox, respects ignores and mutes), `/seen <player>`, `/whois <player>` (gamemaster, includes UUID, nickname, economy balance, ping, location, playtime, and mail count), `/playtime [player]` (`/pt`), `/afk [reason]` (`/away`, `allium.afk` granted by default, movement clears AFK), `/nick <nickname|off>` and staff `/nick <player> <nickname|off>`, `/realname <query>`, and `/near [radius]`.
- **Text pages & broadcasts** (`info.txt`, `rules.txt`, `motd.txt`, `custom.txt`, `broadcasts.txt`): `/info`, `/rules`, `/motd`, `/customtext` (`/ctext`) with `[section|page] [page]`, `/inform <player> [section|page] [page]` (gamemaster), and `/broadcasts [next|send <section>]` (gamemaster). Supports Essentials `#section,alias` chapters, `##` comments, player-specific overrides (`info_steve.txt`), 9-line pagination, `&` color codes, and `{player}`, `{displayname}`, `{online}`, `{max}`, `{server}` placeholders; default files are extracted into `plugins/Allium/customtext/` and file edits apply immediately. Pages left in `plugins/Allium/` by Allium 1.0 are moved there on the first start.
- **Economy & worth** (`economy.properties`, `worth.properties`): `/balance [player]` (`/bal`), `/pay <player> <amount>` (supports `$1.5k`/`2m` shorthand, `/paytoggle` / `/payon` / `/payoff`, and 30s `/payconfirmtoggle` / `/payconfirmon` / `/payconfirmoff`), `/eco <give|take|set|reset> <player> [amount]` (`/money`, `/economy`, gamemaster, works on known offline accounts), `/baltop [page]`, `/worth [item]`, `/setworth <price> [item]` (gamemaster), and `/sell [hand|all]` (sells main hand or main 36 inventory slots without touching equipped armor or offhand). When **EconomyCraft** (`economycraft`) is installed, Allium automatically delegates balances, transfers, `/eco`, `/sell`, and `/baltop` to EconomyCraft's API so the server shares one unified currency; when EconomyCraft is absent, Allium runs its built-in flatfile ledger and exposes `codes.castled.allium.portable.AlliumEconomyApi` for other mods such as GriefPrevention3D. It opens a player’s account on their first login with Allium using `economy.starting-balance` from `config.yml`, even if the player already has world data. It keeps saved balances, including zero.
- **Random teleport & portals** (`modules/rtp.yml`, the same file and keys as on Bukkit): `/rtp [location]` (`/tpr`, `/tprandom`), `/rtp <location> <player>`, `/rtp list`, `/rtp info [location]`, `/settpr <location> <center|minrange|maxrange|shape|miny|maxy|world|remove> [value]`, and `/rtp portal <pos1|pos2|create <name> [location]|remove <name>|list>`. Spots avoid the world border, `excluded-biomes` and `avoid-blocks`; roofed worlds are searched upward below the roof. `teleport.cooldowns.rtp` and the location's `cost` (held during the search, refunded when none is found) apply to players; gamemasters send others, manage portals and locations, and skip both. Walking into a portal sends the player (free, no cooldown) unless they used one within `portal-cooldown`; teleporting into one does nothing. Searches load one chunk per try, at most two tries per server tick. World names may be dimension ids, their path, or Bukkit's `world`/`world_nether`/`world_the_end`. Needs Fabric `1.20.1`+ (with Fabric API's lifecycle events) or NeoForge.
- **Gameplay (gamemaster)**: `/top`, `/bottom`, `/jump` (`/j`, `/jumpto`; `/there` and `/tpthere` do the same for yourself), `/tppos <x> <y> <z> [yaw] [pitch] [world]` (`~` offsets), `/god [player]`, `/speed [walk|fly] <0-10|reset> [player]` (`/walkspeed`, `/flyspeed`), `/ext [player]`, `/burn <player> [seconds]`, `/hat`, `/repair [hand|all]` (`/fix`), `/nv [on|off] [player]`, `/enderchest [player]` (`/ec`), `/workbench` (`/craft`, `/wb`), `/anvil`, `/grindstone`, `/stonecutter`, `/loom`, `/smithing`, `/cartographytable`, `/disposal` (`/trash`), and `/clearchat [player]`. Fabric `1.14` supports `/god`, `/ext`, `/burn`, `/hat`, `/repair` and `/nv`; the others need `1.20.1`+.
- **Silent actions**: `/heal`, `/feed`, `/fly`, `/clearinventory`, `/gmc`, `/gms`, `/gma`, `/gmsp`, `/glow`, `/smite`, `/burn` and `/freeze` take a trailing `-s` to suppress the target's notice. For example, use `/burn Steve 5 -s`. Operators can use the flag unless LuckPerms denies `allium.silent`. Set `verbose-receive-messages: true` in `config.yml` to name the staff member. Targets with `allium.silent.bypass` (operators by default) receive the named notice during silent actions too.
- **Staff anvil and return**: `/anvil <player> [-s]` opens an anvil for the player on versions with workstation support. The flag also suppresses the staff member's success notice. `/back <player> [-s]` (`/return`) uses the player's own teleport history and confirms the move to staff. The named forms require `allium.anvil.others` and `allium.back.others`, respectively.
- **Messages**: every native command answers through the same lang keys as the Paper plugin (`plugins/Allium/lang/<locale>.yml`), so the prefix, colours, wording and `[sound] <id> [pitch] [volume]` lines match; `sounds.defaults` and `sounds.messages.fallback-volume` in `config.yml` fill in what a sound line leaves out. Sounds play in the listener's own dimension. Values such as player names and chat text are inserted as typed, so players cannot colour them. Each JAR, including the per-version ones, carries the default `config.yml` and lang files, and replaces the two-line stand-ins older per-version JARs wrote.
- **Joins**: the MOTD (`motd.show-on-join`), the unread-mail notice, jail enforcement and Discord join/quit notices run on every adapter, including Fabric `1.14` (which bundles Fabric API's 1.14 lifecycle events module).
- **Fabric API**: Fabric `1.20.1` and newer need Fabric API. Without it, Allium logs what to install and stays off; the server still starts.
- **Help**: `/help` replaces the vanilla one, as on Paper: a paged list of the commands the player may use (8 per page, clickable rows and « Previous / Next »), `/help <command>` with every form the player may use, a search over names and descriptions, and "did you mean" suggestions. Operators also get `/help <mod>` and `/help plugin:<name>` (`allium.help.plugins`) and see which mod owns a command (`allium.help.info`). `/allium help [page]` lists Allium's own commands. Descriptions come from the bundled `command-usages.tsv`; the forms are read from the server's command tree.
- **Usage cards**: an Allium command typed without the arguments it needs shows its usage card instead of Brigadier's "incomplete command": the description and one clickable line per form the sender may use, narrowed to where they stopped (`/allium hide group` lists only the `group` forms). Clicking a line puts the command in the chat box.
- **Command hiding** (`modules/hide.yml`, the same file and keys as Paper; off by default): `settings.enabled` hides every command a player's groups do not allow, from what they can run, their command list and tab completion alike, so a hidden command answers like one that does not exist. Group whitelists and blacklists, `inherits`, subcommand rules (`allium hide`, `gamemode creative`), the namespaced settings, `unsafe-commands-list`, `command-suggestion-filters` and `permission-overrides` all apply; a rule written with an alias covers the command under every label. Groups come from LuckPerms (`group.<name>`) when it is installed; otherwise every player is in `default`. Operators (or `allium.hide.bypass` in LuckPerms) skip the rules, and the console, command blocks and functions are never filtered. A player's command list is exactly what they may run, so `tabcompletes` rules do not apply separately here, and the client hint pack (`unknown-command-completion-help-message`) is Paper-only. An unreadable `modules/hide.yml` leaves only bypass holders their commands until a valid reload, as on Paper.
- **`/allium hide`** (`/core hide`, `allium.hide.admin`, operators without LuckPerms) supports `status`, `reload`, `enabled <true|false>`, `resolve <player> <command>` (what decides whether they may run it), `fix <command> <permission>` / `unfix <command>` (permission overrides, checked through LuckPerms, or the operator level without it), and `group <name> create <whitelist|blacklist>|whitelist <true|false>|inherit <commands|tabcompletes> <groups>|add|remove|check [-c|-t|-tc] <rules>`. The `creategroup <name> [whitelist|blacklist]` shortcut defaults to a whitelist. Use `removegroup <name>` to remove a group and its entries in other groups' inheritance lists. Valid edits update the affected section, keep the file's comments, save the previous file as `hide.yml.before-edit` and apply at once.
- **Utilities & staff shortcuts**: `/allium [help|version|reload|hide]`, `/ping [player]`, `/coords [player]`, `/depth`, `/list` (`/who`, `/online`), `/heal [player]`, `/feed [player]`, `/fly [player]`, `/gmc [player]`, `/gms [player]`, `/gma [player]`, `/gmsp [player]`, `/day`, `/night`, `/sun`, `/rain`, `/storm`, `/clearinventory [player]`, and `/broadcast <message>` (`/bc`).
- **Server info (gamemaster unless noted)**: `/gc` (`/uptime`, `/lag`, `/tps`, `/mem`, `/memory`) shows uptime, ticks per second over the last minute (measured from Allium's tick callback, so `N/A` on Fabric 1.14), memory, free disk, players and each world's loaded chunks and entities. `/mutes` (`/mutelist`) lists active mutes, soonest to end first. `/broadcastworld <world> <message>` (`/bcw`, `/bcastw`, `/shoutworld`) broadcasts to the players in one world. `/compass` (`/direction`, every player) names the direction you face and its bearing.
- **Staff tools (gamemaster unless noted, every adapter including Fabric 1.14)**: `/exp` shows your own experience (every player) and, for operators, `/exp <player>`, `/exp give|take|set <player> <amount>[L] [levels|points]` and `/exp reset <player>`; vanilla keeps `/xp`, so Allium's is `/exp` or `/allium:xp`. `/more [amount] [player]` fills or sizes the held stack up to its stack size. `/invsee <player>` opens a player's inventory for viewing and editing while they are online: the 36 storage slots (hotbar first), then their armour (helmet first) and off-hand on the bottom row. `/break` mines the block you look at within 6 blocks as if you had, so drops, tools and protection mods apply. `/spawnmob <mob> [amount] [player]` (`/mob`) summons on the block you look at (within 64) or at a player, up to `spawnmob.limit`; mob ids may be namespaced (`minecraft:cow`, modded mobs) and anything vanilla's `/summon` refuses is reported as unknown.
- **Fun commands (gamemaster, Minecraft 1.20.1+)**: `/smite [player]` (`/lightning`, `/strike`, `/shock`, `/thor`) strikes visual lightning at the block you look at or at a player; it hurts no one and lights no fires. `/explode [player] [power]` sets off an explosion of power 1–10 (default 2) on a player, `/antioch` (`/grenade`, `/tnt`) lights TNT on the block you look at and announces it with `explosion.antioch`, and `/nuke [players...]` rains a 5 by 5 grid of TNT 64 blocks above each player (everyone online by default). Native servers have no crater regeneration, so these three explosions hurt and knock back but break no blocks; Allium sets off its TNT itself a tick before vanilla would, which needs Fabric API's lifecycle events on Fabric. `/fireball [type] [speed] [ride]` (`/fireentity`, `/fireskull`) throws a fireball, `small`, `large`, `arrow`, `skull`, `egg`, `snowball`, `expbottle`, `dragon`, `splashpotion`, `lingeringpotion`, `trident` or `windcharge` along your look at a speed of 0–8 (default 2), riding it with `ride`; its explosions follow the `mobGriefing` game rule. `/skull [owner] [player]` (`/head`, `/playerhead`, `/playerskull`) gives a player head.
- **PvP, command spy, player time and weather (Minecraft 1.20.1+)**: `/pvp [on|off]` (every player; `/pvp <on|off> <player>` for operators, and a row in `/toggles`) turns PvP off for yourself: hits between two players are refused while either has it off, arrows and other projectiles included, and the attacker is told why at most once a second. It is saved in `settings.properties` and needs Fabric API's entity events on Fabric. `/commandspy [on|off]` (`/cmdspy`, `/cspy`, gamemaster) shows you the commands other players run, as `chat.commandspy-format`, for the rest of your session; login and password commands and `moderation.commandspy.ignored-commands` are never shown, and only commands that run are seen (Fabric and NeoForge have no event for typed commands). `/ptime [list|reset|<time|@time>] [player|*]` (`/playertime`) and `/pweather [list|reset|<sun|storm>] [player|*]` (`/playerweather`, gamemaster) give a player their own clock and weather until they leave; times are names (`day`, `noon`, `sunset`, `night`, `midnight`, `sunrise`), `4pm`, `17:30` or ticks, frozen with a leading `@`. On 26.x the time is the dimension's world clock, so the Nether has none.
- **World time and weather (gamemaster)**: `/time` shows the current time. `/time day`, `/time noon`, `/time night` and `/time midnight` set it through the vanilla command. `/weather sun` and `/weather sky` clear the weather. `/weather storm` sets rain. These forms accept the same optional duration as the corresponding vanilla weather commands. Weather changes use the `utility.weather-set` language entry.
- **Kits (Minecraft 1.20.1+)**: the same `plugins/Allium/kits/*.yml` files and item specs as Paper (the bundled `starter.yml` is written when the folder is missing). `/kit [name] [player]` and `/kits` hand out and list kits; a kit needs `allium.kits.<name>` or `allium.kits.*` through LuckPerms, or operator status, as on Paper, and honours `cooldown-seconds`, `one-time` and `cost` (paid from the native economy, refunded if delivery fails). Items go out through vanilla's `/give` in the item syntax the game version reads, so modded items work; a kit is refused whole when the inventory lacks the room. Specs may carry `name:`, `lore:`, `unbreakable`, enchantments such as `sharpness:5`, and raw `[components]` or `{nbt}`; Paper-only tokens (`potion:`, `owner:` and others) and `allium:`/Nexo/Oraxen/CraftEngine items are reported as invalid. `/createkit <name> [cooldown] [once]`, `/showkit`, `/delkit` and `/kitreset <kit> [player]` are for operators; `/createkit` writes each storage slot with its full item data. Claims are kept in `kit-claims.properties`.
- **Autorestart**: `modules/autorestart.yml` (the same file and keys as Paper, off by default) restarts the server at its `times` in its `timezone`, with the countdown broadcasts, `pre-commands` and `save-before-restart`. Players are kicked with `autorestart.kick-message` and the server stops through vanilla's `/stop`, so a start script or panel must bring it back. `/autorestart` (`/ar`, gamemaster) `help`, `time`, `now [delay] [--dry-run]`, `stop`, `reload` and `vote`, and `/voterestart [start|yes|no]` (voting for everyone, starting for operators): a vote that passes restarts within two minutes. Discord relay of restart warnings is Paper-only.
- **Sudo (gamemaster, every adapter including Fabric 1.14)**: `/sudo <player|*> <command|c:message>` (`/esudo`), as in Essentials: the player runs the command as if they had typed it, with their own permission level, or with `c:` says the message in chat through Allium's chat channels and mutes (vanilla chat on Fabric 1.14). `*` does it for everyone online but you. Players with `allium.sudo.exempt` in LuckPerms can be sudoed only from the console.
- **Glow (gamemaster, Minecraft 1.20.1+)**: `/glow <colour|rainbow|off|spectator> [player]` gives a player a coloured outline (the 16 chat colours, or `rainbow` stepping through seven of them) until they leave; `spectator` shows it only while they are in spectator. The colour reaches every player as a team that exists only in the packets they are sent, so no scoreboard team, another mod's included, is changed; the player's name shows in that colour too.
- **Item editing (gamemaster, Minecraft 1.20.1+)**: `/rename <name|clear>` (`/itemname`, `/iname`, `/itemrename`, `/irename`) names the held item, up to 64 characters with `&` colour codes, and `/lore add <text>`, `set <line> <text>`, `insert <line> <text>`, `remove <line>`, `clear`, `copy` and `paste` (`/itemlore`, `/ilore`) edit its lore, up to 32 lines of 100 characters. Names and lore show without the game's italics. Copied lore is kept until the player leaves.

`/mods [page]` lists loaded server mods with their IDs and versions. It uses `allium.mods`
and defaults to operators. With access to the mod groups in `/help`, use
`/help plugin:<mod-id>` to browse a mod's usable commands. In the two-argument staff form
of `/nick`, only the player argument uses fuzzy lookup.

Fabric and NeoForge honor `disabled-commands` in `plugins/Allium/config.yml`. A name or alias
disables its entire family, including the `allium:` forms. For example, this leaves Minecraft's
`/msg` and `/weather` intact, removes Allium's weather shortcuts, and disables `/eco` and its aliases.

```yaml
disabled-commands: [pm, weather, money]
```

`/core reload` updates the command lists of connected players and blocks newly disabled commands
immediately. Enabling a command again works on reload if it was registered at startup. Restart to
free the labels for another mod or to register commands that were disabled at startup.
Disabling `tp`, `time`, `weather` or `help` leaves their original Minecraft behavior available.

On 26.4, the command list follows Minecraft's operator checks on both loaders. NeoForge supplies
a permission set without a player identity for some command suggestions. A command controlled by
a LuckPerms grant or a Hide group can still appear in that list. Allium checks the player's
permissions when the command runs.

With Text Placeholder API installed, Allium expands tokens such as `%player:name%` in chat
formats, language replies, text pages, MOTDs, broadcasts, and conditions. Chat uses the sender's
context. Text pages and broadcasts use the recipient's context. Players' chat messages are
inserted after expansion. [Fabric project](https://github.com/Patbox/TextPlaceholderAPI) ·
[NeoForge port](https://github.com/OffsetMods538/TextPlaceholderAPI-NeoForge)

`%allium:nickname%` returns the player's saved `/nick` or their Minecraft username when no
nickname is set. On Fabric, set `customtabname: '%allium:nickname%'` in TAB's `groups.yml`
under `_DEFAULT_` or the group you want to customize.

LuckPerms permission suggestions include the built-in native nodes after the first player joins.
`/core hide resolve <player> afk` shows the default grant or the effective LuckPerms verdict.

Automatic AFK uses `info.afk` in `config.yml`. The highest-priority tier whose permission and
optional `when` condition match supplies the timers. A missing timer inherits the base value,
and `-1` disables that timer for the tier. `allium.afk.auto` controls automatic entry and
`allium.afk.kick.exempt` exempts players from AFK kicks. With `modules.info: false`, players can
still use `/afk` and return by moving while automatic entry and kicks are off.

On Fabric and NeoForge, scheduled broadcasts and `/broadcasts send` or `next` all apply
`broadcasts.conditions` from `config.yml`. Match the primary section name in `broadcasts.txt`.
Use namespaced dimensions such as `world:minecraft:overworld`. Conditions can use LuckPerms
permissions, game mode, AFK, vanish, and the placeholders `%player_name%`, `%player_gamemode%`,
`%allium_world%`, `%allium_ping%`, `%allium_afk%`, and `%allium_vanished%`. WorldGuard regions are
available on Bukkit. The console receives a copy, and `/toggle broadcast off` disables scheduled
delivery for that player.

## Homes (cross-platform notes)

Bukkit 1.12.2 stores homes in `plugins/Allium/homes/` and uses `allium.sethome.<amount>` / `allium.sethome.unlimited` for higher limits. Homes save the world or dimension, exact position, and facing. Delete an existing name before reusing it. Teleportation requires the saved destination's world to be loaded. The Paper plugin's travel configuration and database use their existing paths and commands.

## Text pages and broadcasts on Bukkit 1.12.2–1.19.4

Use `/info`, `/rules`, `/motd`, or `/customtext` with `[section] [page]` to read the text files in `plugins/Allium/`. Files support `#section,alias` headers, `##` comments, and player-specific files such as `info_steve.txt`. `/inform <player> [section] [page]` displays the recipient's info page. The compatibility runtime fills `{player}`, `{displayname}`, `{online}`, `{max}`, and `{server}`. Click and hover tags render as plain text. Spigot and Paper support raw JSON components and clickable page navigation.

The join MOTD uses `motd.show-on-join` and `motd.join-delay-ticks`. Timed broadcasts read sections from `broadcasts.txt`, use `broadcasts.*` settings from `config.yml` (`enabled`, `interval-seconds`, `order`, `minimum-players`), and skip players without `allium.broadcasts.receive` or who turned them off with `/toggle broadcast off`. Authorized staff can list them with `/broadcasts`, send one by name with `/broadcasts send <name>`, or advance the rotation with `/broadcasts next`. Text edits are read on the next use. Use `/allium reload` to apply scheduling changes.

## Recipe lookup on Bukkit 1.12.2–1.19.4

`/recipe [item] [number]` and its aliases show the server's registered recipes in chat. Players can omit the item to look up what they are holding. Shaped recipes preserve the crafting grid rows, and recipes with alternative ingredients list the available choices when the server exposes them.

`/editsign` (`/sign`) can set or clear individual lines on the sign you are looking at, copy its text, or paste text copied during your session. The command checks spawn protection and honors cancelled Bukkit protection and sign-change events.

`/firework` edits a held rocket. It supports `power <0-4>`, `clear`, and effect options such as `color:red,blue fade:white shape:star effect:trail`. Players with `allium.firework.fire` can launch rockets with `fire [amount|aim]`.

`/potion` lists effects the player can add, accepts options such as `effect:speed power:2 duration:60` and `color:#3366ff`, and can `clear` custom effects. Players with `allium.potion.apply` can apply the held item's custom effects to themselves.

`/unlimited <list|item|clear> [player]` manages blocks replenished after successful Survival placement. It preserves the original item's legacy data and saves the selected block types across server restarts.

## Player settings on Bukkit 1.12.2–1.19.4

`/settings` or `/toggles` shows the player's permitted settings. `/toggle <tpa|msg|pay> [on|off]` changes the same settings as `/tptoggle`, `/msgtoggle`, or `/paytoggle`, and `/toggle broadcast [on|off]` skips or rejoins the timed broadcasts. Teleport auto-accept configured through `/tpauto` also survives a restart. Messaging and teleport choices are saved in `player-settings-legacy.yml`, and payments use the existing economy file.

`/payconfirmtoggle [on|off] ([player])` saves whether outgoing payments require confirmation. With confirmation enabled, repeat the same recipient and amount within 30 seconds to send the payment. Staff with `allium.payconfirmtoggle.others` can change the setting for another known player.

`/paytoggle [on|off] [player]` controls incoming payments. The `/payon` and `/payoff` aliases always set their named state. Staff with `allium.paytoggle.others` can change the setting for another known player.

`/redeem` (`/claimrank`) uses the same `redeem-settings` as the modern runtime. Allium records the UUID and rank as claimed before running its configured console commands. If a command fails, staff can review the logs and deliver any remaining rewards.

`/autorestart` (`/ar`) reads daily schedules, countdowns, and pre-restart commands from `modules/autorestart.yml`. Staff can schedule, cancel, inspect, or dry-run a restart. Players can vote with `/voterestart`. Use a server wrapper to bring the server back after the clean shutdown. Restart notices on this runtime go to the server console and players.

`/clearchat [player]` clears everyone’s chat by default. Targeting another player requires `allium.clearchat.others`. Global clears honor `allium.clearchat.exempt`. The line count comes from `chat.deletion_resend.clear_lines`. A value of zero disables clearing. Previous chat messages are never replayed by this command.

`/clear [player|*] [item] [maxCount]` clears online inventories. `*` targets all visible online players with `allium.clearinventory.all`. The item filter accepts vanilla material names, including comma-separated lists. By default the same request must be repeated within 30 seconds. `/clearconfirmon` and `/clearconfirmoff` save the player's confirmation preference.

`/fly` grants unlimited flight with `allium.fly`. Players with `allium.tfly` can spend banked flight time in Survival or Adventure. Staff can use `/fly <player> <set|add|take> <time>` or `/fly <player> reset` with the corresponding `allium.tfly.<action>` permission, including for known offline players. Balances are saved in `timed-flight-legacy.yml`. Turn on `timed-flight.count-only-while-flying` to spend the bank only during actual flight.

`/toggleslowfall [on|off|status]` saves the flight landing protection preference for players with `allium.fly`. Protection is enabled by default. When Allium removes flight in midair, it applies the Slow Falling effect where available and protects the next landing for up to 15 seconds. Teleporting, landing, or enabling flight again ends the protection.

`/xp` calculates spendable points from the current level and XP bar. Players can inspect visible targets with `allium.xp.others`. Changes require `allium.xp.give`, `allium.xp.take`, or `allium.xp.set`. The command supports `add`, `remove`, `reset`, and level amounts such as `5L`. Selectors require `minecraft.command.selector`. Servers without Bukkit's selector API support plain `@s`, `@a`, `@p`, and `@r`.

`/xpbottle <amount|amountL|all>` withdraws experience into a bottle that can be redeemed with a right click in either hand. `/xpbottle <amount|min-max> <player>` mints bottles for another visible online player with `allium.xpbottle.other`. XP bottles store their amount and signer in item metadata under the same keys as the modern runtime.

`/report`, `/helpop`, and `/escalate` have separate in-game staff recipient permissions. Reports and help requests use independent cooldowns from `moderation.reports.cooldown-seconds`. The console can attribute an escalation with `/allium escalate <staffmember> <target> <reason>`. Legacy reports and escalations go to in-game staff and the server log.

`/kittycannon` launches a kitten, using a tamed baby ocelot on versions before standalone cats. `/beezooka` (`/beecannon`) works on versions with bees. Both mobs disappear in a harmless pop. `/nuke [player...]` drops TNT that can damage entities and leaves blocks intact. Running it without targets in game targets the sender.

`/cheque <amount>` takes the amount from your balance and gives a Money Note; `/cheque <amount|min-max> <player> [signer]` mints an admin note without funds (`allium.cheque.others` or the console); the player and amount may come in either order, and a trailing signer such as `Token Shop` (spaces and `&` colours allowed, `allium.cheque.signer` for players) signs it instead of the issuer's name. Right-clicking a note pays it once. Notes on 1.12.2–1.19.4 carry only an id line; the amount, signer and whether a note was redeemed live in `cheques-legacy.yml`, so a copied or edited note pays nothing.

A command typed with missing or wrong arguments shows its usage card, as on the modern platform: the command's description and one clickable line per form the sender may use, narrowed to the subcommand that was wrong (`/allium hide enabled`). The lines come from `command-usages.tsv`, which the build keeps equal to the command specs.

`/editnick [player]` (`/nickgui`) opens the nickname styling GUI: a colour (`allium.nick.color`), styles, and on 1.16+ preset gradients (`allium.nick.gradient`), with a preview; saving follows `/nick`'s rules. Versions before 1.16 cannot draw hex colours, so the gradient row is left out there. Another player's nickname needs `allium.nick.others`.

Alt detection (`modules.alts`, the `alts` section) runs as on the modern platform: each join records the player's IP, and an account that first used an IP an older account already used is an alt. Alts get the `alts.group` parent group through LuckPerms' command, or Vault when LuckPerms is absent, and holders of `allium.alerts` are told. `/altexempt <add|remove|check> <player> [reason]` keeps an account out and removes the group. `/seen` (`allium.seen.alts`) and `/whois` (`allium.whois.extra`) list linked accounts. The history is stored in `alts-legacy.yml`.

`/delmsg <id>` and `/delmsg <player> <amount>` (`allium.delmsg`, `allium.deletemsg` or `allium.staff`) delete chat messages for everyone. Staff who may delete see a hover with each public chat and `/me` line's id, and clicking it inserts `/delmsg <id>`. On Bukkit 1.20+ those staff also see a `[X]` in front of each line (`chat-hover.delete-button`) that deletes it in one click. On Paper (not Folia), chat from players whose client signs it stays signed (`chat.signed-chat`, on by default), so deleting it removes just that line in place and the client shows "This chat message has been deleted". Signed chat can be reported to Mojang, and a player may see a small `(?)` on hover when the server's formatting changes the text. Other deleted lines are cleared and sent again: unsigned chat (offline mode, Bedrock, clients that don't sign), `/me`, Discord, and signed lines that a re-sync already sent again as plain copies. Everyone who saw such a message gets their chat cleared (`chat.deletion_resend.clear_lines`, optionally followed by `chat.deletion_resend.header`) and their remaining messages sent again. Allium keeps up to 4096 messages, 200 per player, for 15 minutes. Messages from other plugins are not kept, so they are not sent again after a re-sync.

Server taxes follow `economy.tax` as on the modern platform: with `apply-to.pay`, `/pay` sends the amount less the tax and the tax goes to the tax account (`account-name`); with `apply-to.cheques`, a player cheque is worth its amount less the tax. `allium.tax.exempt` pays none. `/tax` shows the rate and, with `allium.tax.balance`, the account. `/tax impose <player|*|**> <percent>` takes a percentage of one player's, everyone online's or (`allium.tax.impose.offline`) every account's balance and leaves each taxed player a mail receipt. `/tax history [player] [page]` lists impositions; clicking one refunds it, and `/tax refund <id|player> [percent] [confirm]` asks for confirmation before paying back. History is kept in `tax-legacy.yml`.

Powertools are read from `plugins/Allium/tools/*.yml` with the modern schema. Triggers: `left`, `right`, `shift-left`, `shift-right`, `swap`, `drop`, `on-break`, `on-interact-entity`, `on-hit` and `on-consume`. Actions: `command`, `console`, `message`, `actionbar`, `sound`, `particle`, `potion` and `grant`. Each binding's `hand`, `sneak`, `worlds`, `require-permission`, `cooldown` and `cancel-interaction` apply, and so do the tool's use permission, `uses` and click guard. Console actions follow `powertools.console-allowlist` and `powertools.block-selectors`, and only the modern placeholders are filled in. `allium.powertool.bypass` or the tool's bypass permission skips cooldowns, and skips uses unless `uses.bypassable` is false, as on vouchers. Items before 1.14 carry no hidden data, so a tool item ends with a dark `powertool:<name>` line and keeps its uses in a `Uses left` line. `/powertool list|info|get|give|enable|disable|toggle|reload` and `/ptt` work. Editing tools in game needs 1.20+, so here you edit the file and run `/powertool reload`. `/voucher give|list|reload` and `/vouchers` handle the powertools named `voucher_<name>`. The `on-fish` trigger (with its `fishing` states) and the `ride`, `mount` and `release` actions work too. A tool that uses an action this platform lacks (`tree_fell`, `disarm`, `obliterate`, `block_replace`), the `ride` action's `claim` option (the claim handcuffs) or one of Allium's own items is listed as needing 1.20+.

The Handcuffs (`tools/handcuffs.yml`, installed once as on the modern platform and recorded in `tools/.defaults`) are an unbreakable fishing rod here. With `allium.restrain`, cast at a player and reel them in: they ride you, stacked on anyone you already restrained. A restrained player cannot get down, run commands other than `restraints.allowed-commands`, break, place, use, drop or pick up items, fish, attack or be hurt. Before 1.13 getting down cannot be cancelled, so they are seated again a tick later. Press Q with the handcuffs to let everyone go. A restrained player who logs out runs `restraints.commands-on-quit`. `/unrestrain [player]` (`allium.unrestrain`) frees everyone restrained, or one player who is restrained or carried. Bukkit will not teleport a player who carries anyone, so let go before teleporting.

Creative manager (`modules.creative`, `creative-manager` in `config.yml`) runs natively on 1.12.2–1.19.4: per-action `allium.gamemode.creative.<action>` restrictions, blacklists (`blocks`, `entities`, `items`, `commands`, `protect-tnt`), separate creative and survival/adventure inventories (`creative-inventories-legacy.yml`), creative armor, potion-effect clearing on mode switch, creative-menu item lore/sanitization/enchanted/potion refusals, creative-placed block loot protection (`creative-placed-blocks-legacy.yml`), gamemode restore on join, gamemode audits, and spectator teleport protection. `/creativemanager` (`/cm`, `/allium creativemanager`) provides the paged list and flag-editor GUIs and `player|group <name> edit|list|check|add|remove [flag]` via LuckPerms or Vault reflection (read-only when neither is installed).

Inventory snapshots and `/restore [player]` (`modules.restore`, the `restore` settings in `config.yml`) run natively on 1.12.2–1.19.4. Snapshots follow `snapshot-on` (`death`, `login`, `logout`, `world-change`, `gamemode-change` before the creative manager swaps inventories, and `autosave` every `autosave-minutes`), keep the 36 storage slots, armor, off-hand, selected hotbar slot, experience, ender chest and position, and are pruned to `max-snapshots-per-player` and `retention-days`. Each is one YAML file in `plugins/Allium/restore/<uuid>/`, with items in Bukkit's own item format, so a snapshot taken on one version reads on a newer one. `/restore` opens your history and `/restore <player>` (`allium.restore.others`) another player's, 45 per page, newest first; a snapshot opens a read-only panel laid out like the inventory screen whose buttons restore everything, the inventory (with the selected slot), the armor and off-hand, or the experience to its owner, open its ender chest (restorable too), or teleport you to where it was taken. A restore replaces those parts and closes the owner's open inventory; for an offline owner it waits in `restore/pending/` and is applied when they next join. Editing panels and saving MANUAL snapshots are Paper-only.

`/allium import essentials [apply <run>]` (`allium.import`) imports Essentials/EssentialsX data (`userdata/*.yml`, `warps/*.yml`, `jail.yml`/`jails.yml`, `spawn.yml`, `kits.yml`/`config.yml`, `worth.yml`, and `config.yml` `enabledSigns`) on 1.12.2–1.19.4 using the same dry-run-then-apply workflow as the modern runtime. Dry runs read `plugins/Essentials` (or the `source` and `worlds` mappings in `plugins/Allium/import/essentials.yml`) read-only and write `plan.json`, `records.jsonl`, and `summary.txt` under `plugins/Allium/import/essentials/<run>/`. Applying requires an empty server (refusing logins while running), an unapplied run ID, and matching `sourceSha256` and `planSha256` hashes, writes non-conflicting records into the legacy flatfile stores, records replay hashes in `import/essentials/ledger-legacy.yml`, and reloads the affected modules immediately.

## Chat and chat filter on Bukkit 1.12.2–1.19.4

Public chat formatting (`enable-chat-formatting`, `chat-format.default`, `chat-format.groups.*`, optional Vault prefix/suffix/group lookup), channels (`/channel`, `/g`, `/global`, `/shout`, `/l`, `/local`, `/a`, `/ac`, `/amsg`, `/staffchat`, `#staff` and `>global` shortcuts), local radius, `?` global questions (`allium.chat.question`), `@<player>` mention highlights and sounds (`allium.chat.mention`, `allium.chat.receive.mention`), URL permission gating (`chat.urls.enabled`, `allium.chat.url`), `/me` (`/action`), and `join-and-quit-messages` (including optional `first-join` and `broadcast-scope: world`) run natively on 1.12.2–1.19.4. Channel selections are saved in `chat-channels-legacy.yml`.

Opt-in `chat.filter.*` rules (phrase tokens/phrases/substrings/exceptions with leetspeak normalization and split-letter detection, repeat-similarity window with flood-suffix stripping and whitelist, rate-limit min-interval and burst caps, `block` vs `alert-only` mode, `allium.chat.filter.bypass`, and `allium.chat.filter.alerts` staff notices) share the same `ChatFilterEngine` logic as 1.20–26.3 and apply to both chat and `/me`.

## Command hider (`modules/hide.yml`) on Bukkit 1.12.2–1.19.4

Opt-in `modules/hide.yml` command filtering (`modules.hide`, `settings.enabled`) runs natively on 1.12.2–1.19.4 using the shared `HidePolicyEngine` group, inheritance, whitelist/blacklist, and double-slash (`//wand`, `//set`) rules. It filters command execution (`PlayerCommandPreprocessEvent`), tab completion (`TabCompleteEvent` on 1.12.2–1.19.4 plus dynamic `PlayerCommandSendEvent` root-tree filtering on 1.13–1.19.4), and `/help`, supports Vault/LuckPerms group lookups via reflection, honors `allium.hide.bypass`, and exposes `/allium hide <status|reload|enabled|resolve|fix|unfix|group|creategroup|removegroup>` (`allium.hide.admin`).

`/rtoggle` (`/replytoggle`) switches `/reply` between the last person you messaged and the last person who messaged you. The selected mode survives a restart. Message history used to pick the recipient lasts for the current session.

Teleport commands and tab completion accept partial usernames, nicknames, and close typos. Teleporting another player with `/tp <player> <target>` requires `allium.tp.others`.

`/tppet [player]` and `/tpent [player]` (`/tpmob`) toggle pet and mob selection for teleportation. Selected mobs show a persistent yellow dust particle highlight above their head on 1.12.2 (and entity glow with yellow dust fallback on 1.13–1.19.4), and follow when the player teleports or uses `/tphere` or `/there`.

`/spectate <player>` uses the same `spectate-commands` configuration as the modern runtime. Entries can run as the console or use `player:` to run with the staff member's permissions.

`/tpoffline <player>` uses known logout locations saved in `logout-locations-legacy.yml`. Saved positions from vanished players require `allium.vanish.see`. When the named player is currently online, the command checks visibility and uses their current location.

## Updates on Bukkit 1.12.2–1.19.4

`/allium update [status|check|download|rollback]` and `/allium changelog [new|<version>]` work as on
Paper, with the same permissions and `updates:` settings. The changelog shows in chat with clickable
buttons. A download fetches `Allium-Legacy-<version>.jar`, checks it against the release's
`SHA256SUMS.txt` and stages it in the server's update folder for the next restart. Addons are
Paper-only, so they are not part of a Legacy update.

## Command coverage on Bukkit 1.12.2–1.19.4

Allium-Legacy answers every command the Paper plugin declares except `/scale` (player size arrived in Minecraft 1.20.5). A few need a newer game than 1.12.2 and say so on older servers: `/ice` (the frost overlay, 1.17+) and `/rest` (1.13+).

## Development build

Run Gradle with JDK 25. JDK 17 and JDK 21 are also required by the build.

```sh
./gradlew -PmodPlatforms=true -PdistributablePack=true platformJars
```

| Artifact staged in `build/platforms/` | Installation |
| --- | --- |
| `paper/Allium-Paper-<version>.jar` | `plugins/` on Bukkit, Spigot, Paper, Purpur, or Folia for Minecraft **1.20–26.3** |
| `legacy/Allium-Legacy-<version>.jar` | `plugins/` on Bukkit, Spigot, or Paper for Minecraft **1.12.2–1.19.4** |
| `fabric/Allium-Fabric-<version>.jar` | `mods/` on Fabric. See the supported versions below. |
| `neoforge/Allium-NeoForge-<version>.jar` | `mods/` on NeoForge. See the supported versions below. |

`./gradlew paperPlatformJar` stages only the unified Bukkit/Spigot/Paper/Folia artifact. Existing `shadowJar` consumers can continue to use `build/libs/Allium.jar` (identical bytes).

## Fabric server requirements

Use Fabric Loader 0.19.3 or later. The jar selects its adapter at startup. Replace any older version-specific Allium Fabric jar in `mods/` with the combined jar.

| Minecraft | Java | Fabric API |
| --- | --- | --- |
| 1.14 | 8 | Bundled Fabric API Base and Fabric Commands v0 |
| 1.20.1 | 17 | Install Fabric API for 1.20.1 |
| 1.21.11 | 21 | Install Fabric API for 1.21.11 |
| 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4 | 25 | Install Fabric API for your exact Minecraft version |

Build only this jar with `./gradlew -PmodPlatforms=true :allium-fabric-universal:stagePlatformJar`. The older adapters use Loom's remapping toolchain. [Fabric Loom](https://docs.fabricmc.net/develop/loom/)

## NeoForge server requirements

| Minecraft | Java | NeoForge |
| --- | --- | --- |
| 1.20.2 | 17 | 20.2.93 |
| 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4 | 25 | NeoForge for the exact Minecraft version |

On NeoForge 26.4, Allium checks its own permissions and hide.yml rules when a command runs. NeoForge 26.4 gives command requirements no way to tell which player is asking, so every player's command list and tab completion include Allium's commands. Vanilla commands keep their operator-level filtering. Fabric 26.4 filters both through Fabric API's permission API.

Build only this jar with `./gradlew -PmodPlatforms=true :allium-neoforge:stagePlatformJar`. The task runs the 1.20.2 adapter build with Gradle 8.14.5 and JDK 17. The jar includes the metadata each loader generation expects and selects its adapter at startup. [NeoForge 1.20.2 build template](https://github.com/NeoForgeMDKs/MDK-1.20.2-NeoGradle)

## Development adapters

| Development artifact in `build/platforms/` | Build command | Server dependencies |
| --- | --- | --- |
| `adapters/fabric/Allium-Fabric-1.14-<version>.jar` | `./gradlew -PmodPlatforms=true :allium-fabric-1.14:stagePlatformJar` | Minecraft 1.14, Java 8, and Fabric Loader 0.16.14 or later. The JAR bundles the matching Fabric API Base and Fabric Commands v0 modules. |
| `adapters/neoforge/Allium-NeoForge-1.20.2-<version>.jar` | `gradle -p platforms/neoforge-1.20.2 stagePlatformJar` with Gradle 8.14.5 and JDK 17 | Minecraft 1.20.2, Java 17 and NeoForge 20.2.93 |

The Bukkit artifacts use the same plugin name and data folder. Install the jar for your server and remove the old Allium jar before restarting.

| Artifact | Minecraft | Build task |
| --- | --- | --- |
| `Allium-Paper-<version>.jar` | 1.20–26.3 | `./gradlew paperPlatformJar` |
| `Allium-Legacy-<version>.jar` | 1.12.2–1.19.4 | `./gradlew legacyPlatformJar` |

The JARs are staged in `build/platforms/paper/` and `build/platforms/legacy/`. Allium-Paper uses the optional Importer and CreativeManager addons. Allium-Legacy keeps its built-in Essentials importer and CreativeManager.
