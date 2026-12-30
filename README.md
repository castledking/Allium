[![Allium](https://repository-images.githubusercontent.com/1241676082/584be25a-5a5a-4322-a1f8-5d595b62bd59)](https://github.com/castledking/Allium/wiki)

<h1 align="center">The modular essentials, economy, moderation &amp; addon suite for modern Minecraft servers</h1>

<p align="center">
  <a href="https://discord.gg/D6CeVTtJpF"><img alt="Discord" src="https://img.shields.io/badge/Discord-Community-5865F2?style=for-the-badge&logo=discord&logoColor=white"></a>
  <a href="https://github.com/castledking/Allium/releases"><img alt="GitHub Releases" src="https://img.shields.io/badge/GitHub-Releases-181717?style=for-the-badge&logo=github"></a>
  <a href="https://github.com/castledking/Allium/wiki"><img alt="Wiki" src="https://img.shields.io/badge/GitHub-Wiki-181717?style=for-the-badge&logo=github"></a>
  <a href="https://castled.codes"><img alt="CASTLED CODEX" src="https://castled.codes/assets/logo-banner.png" width="140" height="35"></a>
</p>

**Allium** replaces fragmented essentials, economy, sign, mail, moderation, and custom-tool plugins with a modular engine for **Spigot, Paper, Purpur, and Folia**. Official addons add custom crops, trading cards and relics, player and staff menus, custom ores, party locator bars, and spawner crafting.

Every major system can be toggled independently in `config.yml`. Allium integrates with Vault, LuckPerms, PlaceholderAPI, PacketEvents, DiscordSRV, Nexo, CraftEngine, Oraxen, GriefPrevention / GriefPrevention3D, and ResourcePackManager.

Feature configuration lives under `plugins/Allium/modules/`. At startup, Allium moves existing standalone feature files there with their settings and comments intact. If both copies exist, Allium uses the one under `modules/`.

---

## Key Features

- **Complete Essentials & Travel Suite**
  Homes, warps, default & per-group spawns, `/tpa`/`/tpahere`/`/back`/`/rtp`, `/fly` (with persistent timed flight), `/heal`, `/feed`, `/repair`, `/enchant`, `/spawnmob`, `/give` with a full custom item library, `/worth` & `/sell`, kits, custom text pages (`/motd`, `/rules`, `/info`, `/customtext`, kept in `plugins/Allium/customtext/`), scheduled broadcasts, and `/autorestart`.

  If the destination player is flying, accepting `/tpa` or `/tpahere` puts the traveler on the first safe surface directly below them. The same check runs for `/tpauto` and `/tpaall` requests. A hazard, a blocked landing or the void cancels the teleport. The check runs again after a warmup, and a successful arrival clears fall distance and momentum. Staff teleports keep their existing behavior.

  A daytime right-click on a colored bed with `allium.sethome.bed` sets your respawn point and `/home bed`. Straw beds let you sleep while keeping your previous respawn point.

  `/toggles` shows your saved settings for teleport requests, private messages, incoming payments, and timed broadcasts. Players who can fly see their flight there too, unlimited or timed, once they have `allium.toggle.flight`. That permission is off by default and does not grant flight. Use `/toggle broadcast off` to skip the scheduled rotation or `/toggle broadcast on` to rejoin it. `allium.toggle.broadcast` grants access to this setting. `preferences.defaults.receive-broadcasts` sets the default for players without a saved choice. A timed broadcast with a condition in `broadcasts.conditions` goes only to the players who match it, such as `'!permission:group.voted'` or `'%vault_eco_balance% >= 1000 && !afk'`. The Menus addon's `when` reads the same conditions.
  Use `/i leathergear` for a full set or `/i lset -e` to wear it. To give Alex gold armor and all five tools, use `/give Alex gset,gtools -e` on modern Bukkit or `/allium:give Alex gset,gtools -e` on [Fabric and NeoForge](platforms/README.md) for Minecraft 1.20.1 and later. The `-e` flag fills empty armor slots and puts any extra pieces in inventory. Customize sets under `aliases` in `plugins/Allium/itemdb.yml`, then run `/core reload`. Existing aliases take priority over bundled defaults.

  ```yaml
  aliases:
    leathergear: LEATHER_HELMET,LEATHER_CHESTPLATE,LEATHER_LEGGINGS,LEATHER_BOOTS
    starter: leathergear, wtools, BREAD:8
  ```

  Armor names end in `gear` or `set`. The prefixes are leather (`l`), chainmail (`ch`), copper (`c`), iron (`i`), gold (`g`), diamond (`d`) and netherite (`n`). Tool sets end in `tools` and use wood (`w`), stone (`s`), copper, iron, gold, diamond or netherite. Copper requires a server with copper gear. Each tool set includes a sword, pickaxe, axe, shovel and hoe. Allium checks every item in a set before giving any of them.
####
- **Journaled Economy & Vault Provider**
  Single-server ledger on SQLite, MySQL, or MariaDB with optional Vault integration, `/bal`, `/pay`, `/baltop`, `/eco`, `/paytoggle`, `/payconfirm`, transaction taxes with refund audit trails, signed physical bank cheques (`/cheque`), and safe cross-module reservations for paid signs, kits, and mail gifts. Any command, other plugins' included, can have a price and a cooldown under `command-policy.commands`. The money is held while the command runs and taken only if it reports success, and cooldowns survive restarts. Full support for Geyser/Floodgate `.`-prefixed Bedrock usernames.
  ```yaml
  economy:
    vault-provider-enabled: true
    starting-balance: '100.00'
  ```
####
- **22 Interactive Signs & Short Price Formatting**
  Full non-shop EssentialsX sign parity: `[Balance]`, `[Warp]`, `[Kit]`, `[Mail]`, `[Heal]`, `[Repair]`, `[Disposal]`, `[Info]`, `[Color]`, `[Workbench]`, `[Anvil]`, `[Cartography]`, `[Grindstone]`, `[Loom]`, `[Smithing]`, `[Gamemode]`, `[Time]`, `[Weather]`, `[RandomTeleport]` (`[RTP]`), `[Free]`, `[Enchant]`, and `[Spawnmob]` (including `wolf:tamed` owned by the clicking player).
  ```yaml
  sign-short-prices: true       # $1,100 -> $1.1K, $1,500,000 -> $1.5M
  adopt-essentials-signs: false # Automatically adopt legacy dark-blue [Type] signs
  ```
####
- **Dynamic signs and interactive commands on modern Bukkit**

  Use `/sign copy 2` to copy the second line of the sign face you are looking at. Aim at the destination and run `/sign paste` for the same row or `/sign paste 4` for the bottom row. Lines are numbered 1–4 from the top. Use `/sign copy` and `/sign paste` without numbers for the whole face. After copying a whole face, `/sign paste 3` restores just its third line.

  Aim at a sign and use `/dsign create` for four clickable text fields, per-viewer placeholders, refresh rate and range. Use `/icmd` separately for right-click actions. A sign face can have both. For example, run these commands and aim at the target before binding.

  ```
  /icmd new welcome
  /icmd add [msg] "&aWelcome, [playerName]!"
  /icmd add [sound] BLOCK_NOTE_BLOCK_PLING 1 1
  /icmd add [delay] 20 ticks
  /icmd add [player] /rules
  /icmd save
  /icmd bind
  ```

  `/icmd edit welcome` opens the editor. Use `/icmd bind entity` for a mob, `/icmd unbind [block|entity]` to detach, and `/icmd delete welcome` to retire a list. Saved lists live in `Allium/interactive-commands.yml`. Both `[chat]` and `[player]` send ordinary text or run a slash command as the clicker. Use `[msg]` for a private formatted message or tellraw JSON. Other actions include `[console]`, `[broadcast]`, `[actionbar]`, `[title]`, `[subtitle]`, and `[perm] <node>` to stop the remaining actions when the clicker lacks permission.

  For a sign with separate destinations, write **Spawn** on the first line and **Shop** on the second. Aim at that face of the sign when you run `/icmd bind`.

  ```
  /icmd new destinations
  /icmd add [line:1] [player] /warp spawn
  /icmd add [line:2] [player] /warp shop
  /icmd save
  /icmd bind
  ```

  Right-click the text you want. Lines run from `[line:1]` at the top to `[line:4]` at the bottom on standing, wall and hanging signs. Prefix each action for a row, including delays and permission checks. Untagged actions run on every click in list order. All rows share the list's cooldown. Clicking a row with no matching or shared actions leaves the cooldown untouched. The editor offers `[+ Line 1]` through `[+ Line 4]` and tab completion. The separate `/icmd line` command controls public sign text.

  To make a reusable warp sign, create `/icmd new travel`, add `/icmd add [player] /warp $1`, set `/icmd public on` and `/icmd line 1 &aTravel to $1`, then `/icmd save`. Write `[ic:travel]` on the first sign line and the warp name on the second. Lines 2–4 supply `$1`, `$2`, and `$3` as single names or numbers. Only publish actions whose arguments you trust sign creators to choose.

  Give `allium.ic` only to trusted editors. Console actions also require `allium.ic.console` to manage. Public sign creation requires `allium.interactivesign.<name>` or `allium.interactivesign`. Players have `allium.ic.use` by default. Restrict a list with `/icmd permission <node>` or `/icmd cooldown <ticks>`, then save.
####
- **Seamless Essentials / EssentialsX & Legacy Migration**
  On Allium-Paper, install the Importer addon and restart before running a read-only dry run. Applying the reviewed plan uses an automatic login fence:
  ```
  /allium addon download importer
  /allium import essentials
  /allium import essentials apply <run>
  ```
  Imports balances, homes, warps, spawns, logout locations, legacy & structured mail, nicknames, ignore lists, preferences, jails, active mutes, jailed players, account names, and `enabledSigns` — and automatically converts existing dark-blue Essentials world signs into Allium signs on load or click. Upgrading from legacy Allium (`0.x`) also migrates `config.yml`, `modguard.yml`, `autorestart.yml`, `explosions.yml`, and addon configs automatically on first boot.
####
- **Official Addon Ecosystem & In-Game Installer**
  Heavier gameplay features ship as modular addons in `plugins/Allium/addons/` and can be installed directly from GitHub Releases or toggled on/off without removing their jars:
  ```
  /allium addon list
  /allium addon download <addon>
  /allium addon enable <addon>
  /allium addon disable <addon>
  ```
  | Addon | Jar | Description |
  | --- | --- | --- |
  | **CreativeManager** | `Addon-CreativeManager-<version>.jar` | Creative inventory separation, placement and loot restrictions, and the creative permission editor. |
  | **Crops** | `Addon-Crops-<version>.jar` | Custom crops, fertilizers, sprinklers, Kitchen baking & pies, and Jade overlays. |
  | **Curios** | `Addon-Curios-<version>.jar` | Trading cards, 7-slot Relics equipment, textured menus, `/frame`, and chat hover frames. |
  | **[Discord](addons/discord/README.md)** | `Addon-Discord-<version>.jar` | Public chat relay, inventory and Ender Chest images, linked accounts and Discord slash commands on Paper, Folia, Fabric and NeoForge. |
  | **Importer** | `Addon-Importer-<version>.jar` | Reviewed migrations from EssentialsX and legacy Allium. |
  | **Menus** | `Addon-Menus-<version>.jar` | Player settings, homes, warps, shop, and staff panels with native dialogs and inventory fallbacks. |
  | **Ores** | `Addon-Ores-<version>.jar` | Deterministic CraftEngine custom ore generation, `/pregen`, and Jade ore overlays. |
  | **PartyLocator** | `Addon-PartyLocator-<version>.jar` | `/party` groups and vanilla `1.21.6+` locator bar integration. |
  | **[ServerManager](addons/servermanager/README.md)** | `Addon-ServerManager-<version>.jar` | Use `/sm editor` for web files and textures, `/sm edit` for the in-game editor, `/sm console` for the live console and `/sm pm` for plugin reloads and world rules. Includes GitHub watches. |
  | **[Voting](addons/voting/README.md)** | `Addon-Voting-<version>.jar` | Votifier, reward queues, grouped broadcasts and an optional vote portal. Included in the 26.x Fabric and NeoForge builds. |
  | **SpawnerCraft** | `Addon-SpawnerCraft-<version>.jar` | 208+ signed mob head drops, Spawner Changers, and multi-recipe slideshow guides. |
####
- **In-Game Updates & Changelog**
  Staff with `allium.update.notify` hear when a new Allium release is out. After an update, staff with `allium.update.changelog` see what changed in a dialog on supported Paper, Fabric and NeoForge versions. Older Paper and Spigot use a book. Legacy and older Fabric and NeoForge use chat. One click downloads the new JAR and, on Paper and Spigot, your installed official addons. Allium checks each file against the release's SHA-256 sums and stages it for the next restart.
  ```
  /allium update [status|check|download|rollback]
  /allium changelog [new|<version>]
  ```
  Set `updates.check: false` in `config.yml` to turn the checks off, or `updates.channel: beta` to be offered pre-releases.
  On Fabric and NeoForge, Allium keeps the running JAR's filename and installs the verified update at shutdown on Linux and macOS. On Windows, stop the server and replace the running JAR with the staged file at the path printed by the update command.
####
- **Staff Alerts**
  On modern Bukkit servers, staff with `allium.core.alerts` receive live addon notices and can read the latest 200 with `/core alerts [page]`. ServerManager records reload requests and their outcomes here, along with upstream changes that need review.
####
- **Debug Lines**
  `/core debug` lists the types of debug lines and which are on, and `/core debug <type> [on|off]` turns one on or off without a restart. `hide` reports each command Hide cannot find a permission for, with the `/core hide fix` line that names one, and every command it refuses and why. `chat` shows how each line is delivered and how `/delmsg` deletes it. `modguard` shows what each client reports. `general` covers config keys, backups and the resource pack.

  Use `/searchplaceholder balance` to find placeholder names and `/checkplaceholder Alex %allium_balance%` to see Alex's value. Use `/searchcommand <keyword>` and `/searchperm <keyword>` to find command labels and permission nodes. On Bukkit, placeholder search covers Allium's names and the metadata published by installed PlaceholderAPI expansions. `%expansion_…%` marks an installed expansion with no published list.
####
- **Offline login locations**
  On modern Bukkit servers, including Folia, stand where you want a known offline player to arrive and run `/settpoffline Alex` or `/setotp Alex`. Staff need `allium.tp.offline.set` (defaults to operators). Tab completion suggests offline players. The latest assignment saves your world, coordinates and facing direction and survives restarts.

  The assignment takes priority over spawn-on-join and clears after a successful move. If the world is unavailable or the move is blocked, Allium retries on the next login. This leaves the player's `/back` history intact. Use `/tpoffline Alex` to visit their last logout location.
####
- **Offline gamemodes**
  On modern Bukkit servers, including Folia, use `/gamemode survival Alex` or `/gms Alex` with the player's exact name. Online players switch immediately. For a known offline player, Allium saves the latest request by UUID in `plugins/Allium/pending-gamemodes.yml` and applies it when they next join. The request survives restarts and takes priority over CreativeManager’s automatic mode restoration. If another plugin cancels the switch or CreativeManager cannot swap inventories, Allium retries on the next login.

  Staff need `allium.gamemode.offline` (defaults to operators) alongside `allium.gamemode`, `allium.gamemode.others` and the selected mode’s permission, such as `allium.gamemode.survival`. The shortcuts `/gms`, `/gmc`, `/gma` and `/gmsp` support `-s`.
####
- **Silent Staff Actions**
  Staff with `allium.silent` can suppress the target’s action notice with `-s`, as in `/feed Steve -s`. Set `verbose-receive-messages: true` in `config.yml` to name the staff member. Targets with `allium.silent.bypass` receive that named notice during silent actions too. The flag works with `/feed`, `/heal`, `/fly`, `/god`, `/gamemode` and its shortcuts, `/speed`, `/ext`, `/nv`, `/smite`, `/glow`, `/clearinventory`, `/ice`, `/rest`, `/burn` and `/freeze` on the platforms that support each flag. Put `-s` last for `/freeze` and on Fabric or NeoForge.
  `/anvil <player> [-s]` opens the anvil for another player with `allium.anvil.others`. The flag also suppresses the staff member’s success notice for this command. `/back <player> [-s]` (`/return`) sends the player to their own saved location with `allium.back.others` and confirms the move to staff.
####
- **Chat, Hover Tooltips, Message Deletion & Offline Mail**
  Static RGB/MiniMessage chat formatting with per-group `chat-format.groups`, hover tooltips, packet-level `/deletemsg` resync, `@mentions` (optional title and action-bar alerts with AFK variants, `@everyone`, `@staff` and custom groups, console commands on mention, a cooldown and per-message limit, and `/mentions [on|off]` per player), `[item]` to show the held item with its tooltip, `[inv]` and `[ender]` to share a read-only copy of an inventory or ender chest, `[ping]`, `[pos]`, `[money]`, `[playtime]` and custom chat tokens, clickable links, an opt-in caps filter, silent join and quit for `allium.silentjoin` and `allium.silentquit`, persistent `/nick`, private messaging (`/msg`, `/reply`, `/ignore`, `/msgtoggle`, `/messagesounds`, `/socialspy`), and offline text mail & atomic item gifts (`/mail`).

  Share `[item]`, `[offhand]`, `[inv]`, `[armor]` or `[ender]` in chat, or use `/chatshow <type>`, `/showchat <type>` or `/viewchat <type>`. Try `/viewchat inv`. Tab completion lists the types available to you. Other built-ins include `[ping]`, `[pos]`, `[money]`, `[playtime]`, `[gametime]` and `[time]`. The command needs `allium.chatshow` and the same per-type permission as the token. Configure types in `modules/chat.yml`.

  The [Discord addon](addons/discord/README.md) can post the actual shared slots as PNGs in configured public channels. It is off by default. On Fabric and NeoForge, see the [native command guide](platforms/README.md) for hover previews, PowerTools and game mode shortcuts.

  On Paper, text shown on screen can animate. `<shift>`, `<pulse>`, `<sparkle>` and `<gradient:#a:#b:scroll>` move their colours. `{animation:<name>}` steps through frames you set in `modules/animations.yml`. It shows up in the optional AFK action bar (`info.afk.action-bar`) and the optional teleport warmup boss bar (`teleport.warmup-bar`), which empties as the warmup runs out.
####
- **Moderation, Discord Feeds, `/restore` & ModGuard**
  - Persistent discipline commands (`/ban`, `/tempban`, `/ipban`, `/mute`, `/jail`, `/freeze`, `/warn`, `/notes`, `/vanish`, `/invsee`, `/enderchest`) with `/report` and `/escalate` Discord webhook/DiscordSRV feeds. `/vanish` takes PremiumVanish-style levels when `moderation.vanish.layered-permissions.layered-see-and-use-permissions` is on: `allium.vanish.level<n>` is how strongly you vanish, `allium.vanish.see.level<n>` how strong a vanish you can see (the plain permissions are level 1), and `/vanish <level>` / `/vanish setlevel <level>` (`allium.vanish.setlevel`) pick a level.
  - Interactive `/restore` inventory & ender chest snapshot editor with retention pruning.
  - **ModGuard** (`modules/modguard.yml`): client brand, plugin channel, Forge/Lunar mod list, and PacketEvents sign translation probe detection with `/allium modguard <reload|alerts [on|off]>`.
  - **Xray** (`modules/xray.yml`, Bukkit 1.20–26.3) records mined blocks and newly discovered veins in Allium's database. `/xray alerts [on|off]` controls your alerts, `/xray glow [on|off]` (spectator only) outlines enabled ores around you, visible only to you — rebinding Swap Hands to `X` toggles it instantly while spectating, and the optional datapack in `datapacks/allium-xray-glow` also puts a toggle button on the Quick Actions key (default `G`), `/xray blocks [ore]` shows tracked groups, `/xray log [ore] [page]` and `/xray log player <player> [ore] [page]` show discoveries with coordinates, `/xray stats [player]` shows totals, and `/xray top [mined|found] [ore] [page]` shows rankings. Each subcommand has an `allium.xray.<subcommand>` permission. `/xray reload` applies ore rules and Discord settings.
    `discord.channels.xray.channel` takes a DiscordSRV channel name or ID. Set `.webhook` for webhook delivery when the bot route is unavailable. `allium.xray.bypass` exempts a player from ore tracking. The bundled rules group normal and deepslate variants and track player-attributed TNT mining for ancient debris.
  - Command hiding (`modules/hide.yml`) and alt-account detection (`/altexempt`).
    Use `/core hide fix <command> <permission>` to map a command whose native permission is unnamed and `/core hide resolve <player> <command>` to check a player's access. `/core hide group <group> inherit <parent>` adds the parent's command and completion rules to the group.
    Use `/core hide group <group> list` to see the mode, parent groups and the group's own command and Tab rules. A `^` in the Tab rules follows the command list. Press Tab after `add` or `remove` to see matching entries in that group. Use `-c` for commands, `-t` for Tab rules or `-tc` for both. Edit inherited rules in the parent group.
    `/core hide user <player> info` shows an online player's selected Hide groups, bypass status and available commands, including allowed subcommands that Tab hides. Use `resolve` to check a specific command line.
####
- **Signed Privileged Tools & Regenerating Explosions**
  HMAC-signed `Mob Disarmer`, `Phantom Obliterator`, `Lazy Axe`, `Handcuffs`, `Claim Handcuffs`, and configurable `/powertool` definitions under `plugins/Allium/tools/*.yml`, plus bottom-up crash-safe regenerating explosions (`modules/explosions.yml`).
  - On modern Bukkit servers, aim at terrain and open `/meteor` (`allium.meteor`, operators by default). Choose Fire, Ice or Void, select power 1–5, then click the nether star. The meteor lands where you aim at launch. Nearby players and mobs get pushed back. The lava, ice and debris are temporary visuals.
  - The entire strike is refused if the crater or its support margin touches a GriefPrevention claim or a local WorldGuard region, including land you own. WorldGuard’s global build and explosion restrictions apply, while unrelated defaults such as fall damage leave wilderness open. Allium checks again at impact. Choose loaded terrain away from containers and other block entities. On Folia, the crater must fit in the region that owns the target.
  - In [modules/explosions.yml](src/main/resources/modules/explosions.yml), tune the five radii, timings, knockback and repair speed under `meteor`. Meteors always rebuild and default to `falling-blocks`. To give creepers or `/explode` the same spiral, change `regeneration.animations.creeper` or `regeneration.animations.explode` from `classic` to `falling-blocks`, then run `/core reload`. Existing configurations use the defaults for missing keys.
####
- **Built-in Resource Pack Delivery**
  Bundles the hide hint, Invsee icons, and legacy tool models. Standalone delivery can include enabled addon packs in the download. ResourcePackManager receives the core and addon ZIPs separately.

---

## Supported Languages

Set `settings.locale` in `plugins/Allium/config.yml` or customize messages and `[sound]` cues under `plugins/Allium/lang/`:

| Code | Language |
| --- | --- |
| `en_US` | English |
| `es_ES` | Spanish |
| `zh_CN` | Simplified Chinese |

With `settings.per-player-locale: true`, each player reads the language file closest to their client's language: an exact match first (`zh_cn` reads `zh_CN.yml`), then another file of the same language (`es_mx` reads `es_ES.yml`). Players with no matching file, and the console, read `settings.locale`. Your own `lang/<locale>.yml` files count too. It works on Paper, Spigot, Folia, Legacy, and on Fabric and NeoForge from 1.21 (1.20.1 and 1.14 do not tell the server the client's language).

---

## Server Compatibility

`Allium-Paper-<version>.jar` and the official addons target Minecraft `1.20` through `26.3` on **Spigot, Paper, Purpur, and Folia** (using region- and entity-owned scheduling with `teleportAsync` on Folia). Live regression coverage includes Spigot `1.20.1` and Paper `26.3`. [Live test results](https://github.com/castledking/Allium/blob/master/tests/live/signs/RESULTS.md)

`Allium-Legacy-<version>.jar` runs on Bukkit-family servers from Minecraft `1.12.2` through `1.19.4` and targets Java 8 bytecode. Use the Java version your Minecraft server requires. It includes its own Essentials importer and CreativeManager.

When upgrading a modern server that uses creative inventory separation or restrictions, install the matching CreativeManager addon before the first restart. It reads the existing `creative-manager` configuration and saved player data.

The Paper JAR targets Java 17. Use the Java version required by your server build and any addons or integrations you install.

| Minecraft version | Server Java |
| --- | --- |
| `1.20`–`1.20.4` | Java 17 on Spigot. Paper recommends Java 21. |
| `1.20.5`–`1.21.11` | Java 21 |
| `26.1` and later in `26.x` | Java 25 |

[Spigot BuildTools requirements](https://www.spigotmc.org/wiki/buildtools/) · [Paper Java requirements](https://docs.papermc.io/paper/getting-started/#requirements) · [Minecraft 1.20.5 release notes](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-20-5) · [Minecraft 26.1 release notes](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-1)

The economy uses `database.type: SQLITE` by default with WAL and `synchronous=FULL`. To use MySQL or MariaDB, set `database.type: MYSQL` and configure `database.mysql`. The economy requires InnoDB with `innodb_flush_log_at_trx_commit=1` and `sync_binlog=1` when binary logging is enabled. [MySQL InnoDB durability settings](https://dev.mysql.com/doc/refman/8.4/en/innodb-parameters.html#sysvar_innodb_flush_log_at_trx_commit) · [MariaDB InnoDB durability settings](https://mariadb.com/docs/server/server-usage/storage-engines/innodb/binary-log-group-commit-and-innodb-flushing-performance)

Use one Allium server per economy schema. Back up the database with `plugins/Allium/.server-id` and your server's `playerdata` directory so pending paid actions can recover after a restore. Changing `database.type` selects a different store. Transfer existing data separately before switching a live server.

### Console colours on Canvas

If the startup banner has colour but `[Allium] Module [info] enabled.` appears plain, check that `settings.console-colors` is `true` in `plugins/Allium/config.yml`. Pandora Launcher Enhanced reads the server output through a pipe. The server's terminal appender can report ANSI colours as unavailable even when the launcher sets `COLORTERM=truecolor`.

For an ANSI-capable console, open the server's **Settings → Java** in Pandora, enable **Custom JVM arguments**, add `-Dterminal.ansi=true` alongside your existing flags and restart the server. Replace `-Dterminal.ansi=false` if present. For a direct launch, place the flag before `-jar`. This setting affects the whole server console.

Three isolated starts with Allium 1.0.6 on Sugarcane (Canvas 26.3, Java 25) reproduced the plain module messages with piped output, restored their colours with the JVM flag, and confirmed that disabling `settings.console-colors` still kept them plain. All three runs left `logs/latest.log` free of ANSI escapes.

---

## Download
### [⬇ Download Allium and Official Addons from GitHub Releases](https://github.com/castledking/Allium/releases)
Also available on [Modrinth](https://modrinth.com/plugin/allium-essentials) (with official addons attached as supplementary files) and [SpigotMC](https://www.spigotmc.org/resources/126462/).

## Documentation
For full setup, configuration, commands, permissions, and addon guides, see the [Allium Wiki](https://github.com/castledking/Allium/wiki).

## Building from Source
Requires JDK 17 and JDK 21:
```bash
./gradlew check paperPlatformJar legacyPlatformJar -PdistributablePack=true
```

The Bukkit builds are staged in `build/libs/platforms/`, alongside the Fabric, NeoForge and Universal jars. Addon jars are staged in `build/libs/addons/`.

The native port provides the shared essentials suite (homes, warps, teleports, `/rtp` with portals, economy, chat, moderation, mail, text pages, and gameplay commands such as `/god`, `/speed`, `/top`, `/hat`, `/repair` and the crafting-station menus) on supported dedicated servers. The Fabric jar covers Minecraft `1.14`, `1.20.1`, `1.21.11`, and `26.1` through `26.4.1`. The NeoForge jar covers `1.20.2`, `1.21.11` and `26.1` through `26.4`. On Fabric `1.20.1` and newer, install Fabric API for your server version. [Native platform build and compatibility targets](platforms/README.md)

## Support
- [📖 Documentation Wiki](https://github.com/castledking/Allium/wiki) — Setup guides, commands, permissions, and configuration reference.
- [🌐 Website](https://castled.codes) — Projects, updates, and downloads from CASTLED CODEX.
- [🐛 Issue Tracker](https://github.com/castledking/Allium/issues) — Report bugs or request features.
- [💬 Discord Community](https://discord.gg/D6CeVTtJpF) — Get support and follow development.
