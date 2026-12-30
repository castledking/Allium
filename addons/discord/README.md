# Allium Discord

Send public Minecraft chat and inventory previews to Discord. A webhook handles outgoing messages. A bot also supports Discord slash commands and optional two-way chat.

## Install

Use the same `Addon-Discord-1.0.7.jar` on all three platforms. Match the core and installed addon versions, including CreativeManager.

- **Paper or Folia** — Put the JAR in `plugins/Allium/addons/` and set `addons.enabled.discord` to `true` in `plugins/Allium/config.yml`.
- **Fabric and NeoForge dedicated servers** — Put the JAR in `mods/` alongside the matching Allium mod. Fabric also needs Fabric API for ordinary chat and interaction events. Use a supported modern adapter (Fabric 1.20.1+, NeoForge 1.20.2+) with Java 17 or newer as required by Minecraft.

Start the server once to generate `plugins/Allium/addons/Discord/config.yml`. Set `enabled` to `true` in that file. Restart after configuring the connection.

## Connect Discord

Keep secrets in the Minecraft server process's environment. The YAML settings `webhook-env` and `bot.token-env` hold variable names only.

- **Webhook** — Set `ALLIUM_DISCORD_WEBHOOK` to the Discord channel's webhook URL.
- **Bot** — Invite a dedicated bot with the `bot` and `applications.commands` scopes. Grant View Channel, Send Messages, Embed Links and Attach Files. Set `ALLIUM_DISCORD_TOKEN` to its token. Enter the quoted Discord server and text channel IDs in `bot.guild-id` and `bot.channel-id`.

`public-channels` defaults to `[default, global]`. Keep the public default channel ID for Paper or Folia and `global` for Fabric or NeoForge. Staff, local and private chat stay out of this bridge. To route another public Paper channel separately, include its ID in `public-channels` and set a dedicated override such as `webhooks.trade: TRADE_WEBHOOK`. Extra channels never inherit the default destination. A configured webhook takes priority over the bot for outgoing chat.

To broadcast Discord messages to everyone in game, enable Message Content Intent for the bot and set `bot.discord-to-game` to `true`. Run only one inbound bridge per channel.

## Link and share

With `bot.commands` enabled, try `/playerlist`, `/playerinfo [player]` and `/resourcepack` in the configured Discord channel. Set `resource-pack` to the public pack link or instructions.

Enable `bot.linking` only on servers with authenticated Minecraft accounts. While online, run `/link <player>` in Discord, then repeat it with the six-digit code sent in game within two minutes. Use `/unlink` to disconnect. Staff can also map quoted Discord user IDs to Minecraft UUIDs under `links`. Players cannot remove these fixed links.

**Successful previews are public.** `/item`, `/inv`, `/ender`, `/armor` and `/offhand` share only your own linked, online character's items. Linking replies and errors are private.

## Verify

Hold an item and send `Look at [item]` in public Minecraft chat. Check Discord for one message with an inline PNG. If the preview is missing, check Allium's chat module, channel exclusions and the player's `allium.chat.item` permission. With inbound chat enabled, send a reply in Discord and look for `[Discord]` in game.

## Minecraft assets

By default `vanilla-assets: auto` detects the running Minecraft version and looks for its client in the local launcher, Prism Launcher, Fabric Loom, NeoForm and ForgeGradle caches. If that version is missing, the enabled bridge fetches Mojang’s launcher manifest and matching client in the background, checks both published hashes and the download size, and stores `cache/minecraft-<version>.zip` in the Discord addon directory. It reads the archive as data and never runs client code. The addon contains no Minecraft assets.

Set `vanilla-assets: local` to use existing files only or `vanilla-assets: 'off'` to disable the lookup. The optional `textures` setting accepts a local pack directory, resource pack ZIP or Minecraft client JAR and takes precedence over the matching vanilla files. Relative paths start in the addon folder. While assets load or if an icon is unavailable, the renderer uses built-in illustrations and labels.

The renderer reads item and block models, tints and texture layers from the packs. It uses the default GUI pose and approximates complex geometry. Dynamic item states, custom model data and per-player resource packs can look different in game.
