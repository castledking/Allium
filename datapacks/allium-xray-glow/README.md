# Allium Xray glow datapack

Puts an "Allium Xray" toggle dialog on Minecraft's **Quick Actions** key
(default `G`, added in 1.21.6). The dialog's button runs `/xray glow`, which
Allium answers itself: tracked ores around a spectating staff member gain
glowing outlines visible only to them. Nothing here runs on a tick, and there
is no function to configure — Allium owns the toggle, its
`allium.xray.glow` permission, the spectator-only check, and the outlines.

## Instant toggle without the dialog (recommended)

A vanilla dialog cannot run anything when it opens — the server hears
nothing until a button is clicked — so this dialog always takes a second
click. For a true one-press toggle, staff instead rebind the vanilla
**Swap Hands** keybind (`Controls → Swap Hands`, default `F`) to `X` and
press it while spectating: Allium toggles the glow immediately, no dialog,
no datapack needed. This datapack is the optional `G`-key alternative.

## Install

1. Requires a 1.21.6+ (or 26.x) server with Allium's Xray module enabled,
   and players on a 1.21.6+ client.
2. Zip the contents of this folder (`pack.mcmeta` and `data/` at the zip
   root, no extra folder), or use the folder as-is. Put it in the world's
   `datapacks/` folder and restart the server (dialogs are a registry entry;
   `/reload` does not pick up new dialog files).
3. In game: **Options → Controls**, find **Quick Actions** and bind it to
   `X` (or leave it on `G`). Pressing it opens the dialog; the button toggles
   the glow and Allium confirms in chat.

If the server already has other dialogs in `#minecraft:quick_actions`, the
key opens the Quick Actions list instead of this dialog directly; pick
"Allium Xray ore glow" from it.

Staff still need `allium.xray.glow` (included in `allium.xray`, default op)
and must be in spectator mode; the dialog button runs the command as the
clicking player, so Allium's own permission and game-mode checks apply.
