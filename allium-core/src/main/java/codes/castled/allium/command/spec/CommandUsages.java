package codes.castled.allium.command.spec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The usage lines shown on a command's usage card ({@code /help <command>}, or when a command is
 * typed with missing or wrong arguments). A command family listed here gets one line per form,
 * each with what it does; any other family falls back to its subcommand usages, then to the usage
 * string the command reported. Syntax is written after the label, so the card can show the label
 * the player actually typed ({@code /gm <mode>} for {@code /gm}).
 */
public final class CommandUsages {

    private CommandUsages() {
    }

    private static CommandUsage u(String syntax, String description) {
        return CommandUsage.of(syntax, description);
    }

    private static CommandUsage u(String syntax, String description, String permission) {
        return CommandUsage.of(syntax, description, permission);
    }

    private static Map.Entry<String, List<CommandUsage>> e(String command, CommandUsage... usages) {
        return Map.entry(command, List.of(usages));
    }

    private static final String HIDE = "allium.hide.admin";
    private static final String CM = "allium.gamemode.creative.manage";
    private static final String PT_EDIT = "allium.powertool.edit";
    private static final String PT_SAVE = "allium.powertool.save";
    private static final String PT_GIVE = "allium.powertool.give";

    private static final Map<String, List<CommandUsage>> USAGES = Map.ofEntries(
            e("heal", u("", "Heals you"), u("<player>", "Heals another player", "allium.heal.others")),
            e("feed", u("", "Fills your hunger"), u("<player>", "Fills another player's hunger", "allium.feed.others")),
            e("interactivecommands",
                    u("list", "List saved interactive commands", "allium.ic"),
                    u("new <name>", "Create a private action list", "allium.ic"),
                    u("edit <name>", "Open the editor for a saved list", "allium.ic"),
                    u("add [line:1-4] <action>", "Append an action, optionally for a sign row, e.g. [line:2] [player] /warp shop", "allium.ic"),
                    u("set <number> [line:1-4] <action>", "Replace an action including its optional sign row", "allium.ic"),
                    u("remove <number>", "Remove one action", "allium.ic"),
                    u("line <1-4> [text]", "Set or clear a public sign display line", "allium.ic"),
                    u("public <on|off>", "Allow players with permission to create signs for this list", "allium.ic"),
                    u("permission <node|none>", "Require a permission to use this list", "allium.ic"),
                    u("cooldown <ticks>", "Set a per-player cooldown", "allium.ic"),
                    u("save [name]", "Save the current list", "allium.ic"),
                    u("bind [block|entity]", "Attach the saved list to the target", "allium.ic"),
                    u("unbind [block|entity]", "Remove the interaction from the target", "allium.ic"),
                    u("cancel", "Discard unsaved changes", "allium.ic"),
                    u("delete <name>", "Delete a list and deactivate its bindings", "allium.ic")),
            e("dsign",
                    u("create", "Make the sign face you are looking at dynamic and open its editor", "allium.dsign"),
                    u("edit", "Open the editor for an existing dynamic sign face", "allium.dsign"),
                    u("remove", "Remove the dynamic sign and show the original text", "allium.dsign"),
                    u("line <1-4> [text]", "Set or clear one of the four lines in the open editor", "allium.dsign"),
                    u("interval <seconds>", "Set the time between updates", "allium.dsign"),
                    u("range <blocks>", "Set how close players must be for updates", "allium.dsign"),
                    u("mode <individual|shared>", "Use each viewer's placeholders or show the same text to everyone", "allium.dsign")),
            e("fly", u("", "Toggles your flight; without allium.fly, your timed flight"),
                    u("<player>", "Toggles another player's flight", "allium.fly.others"),
                    u("<player> add <time>", "Gives timed flight, e.g. 30m, 2h or 1d", "allium.tfly.add"),
                    u("<player> take <time>", "Takes timed flight", "allium.tfly.take"),
                    u("<player> set <time>", "Sets a player's timed flight", "allium.tfly.set"),
                    u("<player> reset", "Removes all of a player's timed flight", "allium.tfly.reset")),
            e("god", u("", "Toggles your god mode"), u("<player>", "Toggles another player's god mode", "allium.god.others")),
            e("mentions", u("", "Flips your mention highlights and alerts"),
                    u("<on|off>", "Turns your mention highlights and alerts on or off")),
            e("toggleslowfall", u("", "Toggles slow falling when you lose flight"),
                    u("<on|off>", "Turns slow falling on flight loss on or off"),
                    u("status", "Shows whether it is on")),
            e("dye", u("<color|hex|rgb|random|clear>", "Dyes the leather armor you hold or wear", "allium.dye"),
                    u("<rainbow|day|biome|health>", "Animates the leather armor you hold or wear", "allium.dye"),
                    u("<player> <color|mode>", "Dyes another player's held or worn leather armor", "allium.dye.others")),
            e("gamemode", u("<mode>", "Changes your gamemode"),
                    u("<mode> <player>", "Changes another player's gamemode", "allium.gamemode.others")),
            e("give", u("<player> <item> [amount]", "Gives a player an item"),
                    u("<player> <item,item...> [amount]", "Gives several items at once"),
                    u("<player> <set> -e", "Gives an item set and equips armor in empty slots", "allium.give"),
                    u("<player> <item> [amount] [key:value...]", "Gives an item with a name, lore, enchantments or other properties"),
                    u("<player> <item> [amount] --overflow=<drop|refuse|partial>", "Chooses what happens when the inventory is full")),
            e("i", u("<item> [amount]", "Gives you an item"),
                    u("<item,item...> [amount]", "Gives you several items at once"),
                    u("<set> -e", "Equips a set such as leathergear in empty armor slots", "allium.give"),
                    u("<item> [amount] [key:value...]", "Gives you an item with a name, lore, enchantments or other properties")),
            e("allium", u("version", "Shows the Allium version"),
                    u("reload", "Reloads the configuration and language files", "allium.reload"),
                    u("debug", "Lists the types of debug lines and which are on", "allium.debug"),
                    u("debug <type> [on|off]", "Turns one type of debug lines on or off (flips it without on|off) and reloads; all sets every type", "allium.debug"),
                    u("status", "Shows Allium's version, modules, addons, storage, hooked plugins and server access", "allium.status"),
                    u("alerts [page]", "Shows recent staff alerts, newest first", "allium.core.alerts"),
                    u("commands [module]", "Lists Allium's commands by module, with those that are off or answered by another plugin", "allium.status"),
                    u("perm [player] <permission>", "Shows whether a player has a permission and where it comes from", "allium.checkperm"),
                    u("perm [player] /<command>", "Shows who answers a command and whether a player may run it", "allium.checkperm"),
                    u("placeholder [player] <text>", "Fills placeholders in text for a player", "allium.checkplaceholder"),
                    u("placeholder list", "Lists Allium's placeholders and PlaceholderAPI's expansions", "allium.checkplaceholder"),
                    u("dump", "Writes a report with the configuration, secrets hidden, to plugins/Allium/dumps", "allium.dump"),
                    u("update", "Shows the running and newest Allium versions", "allium.update.notify"),
                    u("update check", "Checks GitHub for a new Allium release now", "allium.update.notify"),
                    u("update download", "Downloads the newest release for the next restart", "allium.update.download"),
                    u("update rollback", "Removes a downloaded release, or stages the previous JAR after an update", "allium.update.download"),
                    u("changelog [new|<version>]", "Shows what changed in Allium", "allium.update.changelog"),
                    u("sethomes <player> [number|+N|-N|-1]", "Shows or overrides a player's max homes", "allium.sethomes"),
                    u("import lang [apply]", "Imports messages from the pre-recode lang file (a dry run unless apply)", "allium.import"),
                    u("import vouchers [apply]", "Makes a powertool of each pre-recode voucher (a dry run unless apply)", "allium.import"),
                    u("escalate <staffmember> <target> <reason>", "Escalates for a staff member, from the console (legacy /core escalate)", "allium.escalate"),
                    u("import legacy [apply <run>]", "Imports homes, warps and logout positions from legacy Allium", "allium.import"),
                    u("adopt-window <duration>", "Adopts pre-recode privileged tools on first use for a while", "allium.adoptwindow"),
                    u("adopt-window off", "Closes the adoption window", "allium.adoptwindow"),
                    u("creativemanager [gui|active]", "Opens the creative manager. Active lists Creative players", CM),
                    u("creativemanager <player|group> <name> [edit|list|check|add|remove] [flag]", "Edits a player's or group's creative flags", CM),
                    u("hide status", "Shows command hiding status and groups", HIDE),
                    u("hide reload", "Reloads hide.yml", HIDE),
                    u("hide enabled <true|false>", "Turns command hiding on or off", HIDE),
                    u("hide user <player> info", "Lists an online player's hide groups and available commands", HIDE),
                    u("hide resolve <player> <command>", "Shows which permission decides a player's access to a command", HIDE),
                    u("hide fix <command> <permission>", "Maps a permission for a command with no named native permission", HIDE),
                    u("hide unfix <command>", "Removes a permission override", HIDE),
                    u("hide creategroup <name>", "Creates a whitelist hide group", HIDE),
                    u("hide creategroup <name> <whitelist|blacklist>", "Creates a hide group with the chosen mode", HIDE),
                    u("hide removegroup <name>", "Removes a hide group and references to it in inheritance lists", HIDE),
                    u("hide group <name> create <whitelist|blacklist>", "Creates a hide group", HIDE),
                    u("hide group <name> list", "Lists the group's mode, parents, command rules and Tab rules", HIDE),
                    u("hide group <name> whitelist <true|false>", "Switches a group between whitelist and blacklist", HIDE),
                    u("hide group <name> inherit <parent>", "Adds a parent for both command and completion rules", HIDE),
                    u("hide group <name> inherit <commands|tabcompletes> <groups>", "Inherits rules from other groups", HIDE),
                    u("hide group <name> add [-c|-t|-tc] <rules>", "Adds command and tab-complete rules", HIDE),
                    u("hide group <name> remove [-c|-t|-tc] <rules>", "Removes command and tab-complete rules", HIDE),
                    u("hide group <name> check [-c|-t|-tc] <rules>", "Tests rules against a group", HIDE)),
            e("xray", u("alerts [on|off]", "Toggles your ore alerts", "allium.xray.alerts"),
                    u("blocks [ore]", "Lists the configured ore groups and thresholds", "allium.xray.blocks"),
                    u("glow [on|off]", "Toggles glowing ore outlines while spectating", "allium.xray.glow"),
                    u("log [block] [ore] [page]", "Shows recent ore discoveries", "allium.xray.log"),
                    u("log player <player> [ore] [page]", "Shows a player's ore discoveries", "allium.xray.log"),
                    u("stats [player]", "Shows mined and newly found ore totals", "allium.xray.stats"),
                    u("top [mined|found] [ore] [page]", "Ranks players by mining or discoveries", "allium.xray.top"),
                    u("reload", "Reloads Xray settings and Discord routing", "allium.xray.reload")),
            e("help", u("", "Shows the commands you can use"),
                    u("<page>", "Shows a page of the help menu"),
                    u("<command>", "Shows help for one command"),
                    u("<search> [page]", "Searches commands by name and description"),
                    u("<plugin> [page]", "Lists one plugin's commands", "allium.help.plugins")),
            e("msg", u("<player> <message>", "Sends a private message")),
            e("reply", u("<message>", "Replies to the last player who messaged you")),
            e("ignore", u("", "Lists the players you ignore"), u("<player>", "Ignores a player's private messages")),
            e("unignore", u("<player>", "Stops ignoring a player")),
            e("msgtoggle", u("", "Toggles receiving private messages"),
                    u("<on|off>", "Turns receiving private messages on or off"),
                    u("<on|off> <player>", "Turns another player's private messages on or off", "allium.msgtoggle.others")),
            e("messagesounds", u("", "Shows your private-message sound volume"),
                    u("volume <0-1>", "Sets your private-message sound volume"),
                    u("toggle", "Turns private-message sounds on or off"),
                    u("reset", "Goes back to the server's default volume")),
            e("socialspy", u("", "Toggles social spy"), u("<on|off>", "Turns social spy on or off")),
            e("commandspy", u("", "Toggles command spy"), u("<on|off>", "Turns command spy on or off")),
            e("spy", u("", "Shows what you spy on everywhere, with clickable toggles"),
                    u("<player>", "Shows spy status for a player with clickable toggles")),
            e("spectate", u("<player>", "Runs the configured spectate commands for a player")),
            e("kit", u("", "Lists the kits you can claim"), u("<name>", "Claims a kit"),
                    u("<name> <player>", "Gives a kit to another player", "allium.kit.others")),
            e("showkit", u("<kit>", "Previews the items in a kit")),
            e("kitreset", u("<kit>", "Clears your cooldown for a kit"),
                    u("<kit> <player>", "Clears another player's cooldown for a kit", "allium.kitreset.others")),
            e("createkit", u("<name>", "Creates a kit from your inventory"),
                    u("<name> <cooldown>", "Creates a kit with a cooldown, e.g. 1d"),
                    u("<name> <cooldown> once", "Creates a kit each player can claim only once")),
            e("vanish", u("", "Toggles vanish"), u("<on|off>", "Turns vanish on or off"),
                    u("<on|off> <player>", "Turns vanish on or off for another player", "allium.vanish.others"),
                    u("<level>", "Vanishes at a level (layered permissions)"),
                    u("<player> <level>", "Vanishes another player at a level", "allium.vanish.others"),
                    u("setlevel <level>", "Changes your vanish level while vanished", "allium.vanish.setlevel")),
            e("mute", u("<player>", "Mutes a player, or unmutes them if already muted"),
                    u("<player> <reason>", "Mutes a player until they are unmuted"),
                    u("<player> <duration> [reason]", "Mutes a player for a set time, e.g. 30m, 2h or 7d")),
            e("tempbanip", u("<player|ip> <duration> [reason]", "Temporarily IP-bans a player or literal IP address")),
            e("unbanip", u("<player|ip>", "Removes all IP bans for a player or literal IP address")),
            e("togglejail", u("<player>", "Unjails a jailed player, or jails them in the only jail"),
                    u("<player> <jail> [time]", "Jails a player (optionally timed) or toggles their jail")),
            e("jails", u("", "Lists all defined jails")),
            e("jailedplayers", u("", "Lists currently jailed players")),
            e("deljail", u("<jail>", "Deletes an empty jail")),
            e("kickall", u("[reason]", "Kicks every online player except you and exempt staff")),
            e("lockdown", u("", "Turns the lockdown on, or off when it is on"),
                    u("on [reason]", "Keeps out players who cannot bypass it, showing the reason"),
                    u("off", "Lets everyone join again")),
            e("maintenance", u("", "Turns maintenance on, or off when it is on"),
                    u("on [reason]", "Keeps out, and disconnects, players who cannot bypass it"),
                    u("off", "Lets everyone join again")),
            e("checkperm", u("<permission>", "Shows whether you have a permission and where it comes from"),
                    u("<player> <permission>", "Shows whether an online player has a permission and where it comes from")),
            e("checkcommand", u("<command>", "Shows who answers a command and whether you may run it"),
                    u("<player> <command>", "Shows who answers a command and whether an online player may run it")),
            e("checkplaceholder", u("<text>", "Fills placeholders in text for you; a name alone means %name%"),
                    u("<player> <text>", "Fills placeholders in text for an online player")),
            e("searchperm", u("<keyword>", "Finds known permission nodes by name")),
            e("searchcommand", u("<keyword>", "Finds registered command labels by name")),
            e("searchplaceholder", u("<keyword>", "Finds placeholder names without filling them")),
            e("anvil", u("", "Opens an anvil for you"),
                    u("<player>", "Opens an anvil for an online player", "allium.anvil.others")),
            e("back", u("", "Returns you to your previous location"),
                    u("<player>", "Returns an online player to their previous location", "allium.back.others")),
            e("freeze", u("<player>", "Freezes or unfreezes a player"),
                    u("<player> <on|off> [reason]", "Freezes or unfreezes a player, with a reason")),
            e("warn", u("<player> [reason]", "Warns a player and records it"),
                    u("<player> history", "Shows a player's warnings")),
            e("notes", u("<player>", "Reads the staff notes on a player"),
                    u("<player> add <note>", "Adds a staff note")),
            e("enderchest", u("", "Opens your ender chest"),
                    u("<player>", "Inspects another player's ender chest", "allium.enderchest.others")),
            e("nick", u("<nickname>", "Changes your nickname to the given text"),
                    u("off", "Removes your nickname"),
                    u("<player> <nickname>", "Changes the specified player's nickname to the given text", "allium.nick.others"),
                    u("<player> off", "Removes the given player's nickname", "allium.nick.others")),
            e("channel", u("", "Lists the channels you can read"),
                    u("join <channel> [read|write]", "Joins a channel to read it, or to write to it"),
                    u("leave <channel>", "Leaves a channel")),
            e("action", u("<message>", "Describes what you are doing, as * You <message>")),
            e("actionbarmsg", u("<player|all|@a|@r|@s> <message>", "Shows a message in the action bar for a few seconds"),
                    u("<targets> -t:<time> <message>", "Shows it for that long (10 is seconds, or 1m30s), over the AFK bar"),
                    u("<targets> -clear", "Takes the message away"),
                    u("<targets> <message with colours>", "Keeps colours and tags", "allium.actionbar.color")),
            e("delmsg", u("<id>", "Deletes one chat message for everyone"),
                    u("<player> <amount>", "Deletes a player's last messages (1-200)")),
            e("chatshow", u("<type>", "Shares a chat token such as item, inv, ender, armor, offhand or ping", "allium.chatshow")),
            e("chatview", u("<id>", "Opens an inventory or ender chest shared in chat with [inv] or [ender]")),
            e("paytoggle", u("", "Toggles incoming payments"), u("<on|off>", "Allows or refuses incoming payments"),
                    u("<on|off> <player>", "Allows or refuses another player's incoming payments", "allium.paytoggle.others")),
            e("payconfirmtoggle", u("", "Toggles /pay confirmation prompts"), u("<on|off>", "Turns /pay confirmation on or off"),
                    u("<on|off> <player>", "Turns another player's /pay confirmation on or off", "allium.payconfirmtoggle.others")),
            e("sethome", u("", "Sets your default home here"), u("<name>", "Sets a named home here"),
                    u("<name> confirm", "Moves an existing home here")),
            e("home", u("", "Teleports you to your default home"), u("<name>", "Teleports you to one of your homes"),
                    u("bed", "Teleports you to your bed", "allium.home.bed"),
                    u("<player>:<home>", "Teleports you to another player's home", "allium.home.others"),
                    u("<player>:", "Lists another player's homes", "allium.home.others"),
                    u("<player>:bed", "Teleports you to another player's bed", "allium.home.others.bed")),
            e("delhome", u("", "Deletes your default home"), u("<name>", "Deletes one of your homes"),
                    u("<player>:<home>", "Deletes another player's home", "allium.delhome.others")),
            e("renamehome", u("<home> <newhome>", "Renames one of your homes"),
                    u("<player>:<home> <newhome>", "Renames another player's home", "allium.renamehome.others")),
            e("homes", u("", "Lists your homes"), u("<player>", "Lists another player's homes", "allium.homes.others")),
            e("bed", u("", "Teleports you to your bed")),
            e("setwarp", u("<name>", "Creates a warp here"), u("<name> confirm", "Moves an existing warp here")),
            e("warp", u("<name>", "Teleports you to a warp"),
                    u("<name> <player>", "Teleports another player to a warp", "allium.warp.others")),
            e("warpinfo", u("<name>", "Shows a warp's world, coordinates and permission")),
            e("tpaccept", u("", "Accepts your latest teleport request"), u("<player>", "Accepts a player's teleport request")),
            e("tpdeny", u("", "Denies your latest teleport request"), u("<player>", "Denies a player's teleport request")),
            e("tptoggle", u("", "Toggles teleport requests to you"), u("<on|off>", "Allows or blocks teleport requests to you"),
                    u("<on|off> <player>", "Allows or blocks teleport requests to another player", "allium.tptoggle.others")),
            e("tpauto", u("", "Toggles automatic acceptance of teleport requests"),
                    u("<on|off>", "Turns auto-accept for teleport requests on or off"),
                    u("<on|off> <player>", "Turns auto-accept on or off for another player", "allium.tpauto.others")),
            e("tpaall", u("", "Sends a teleport-here request to every online player"),
                    u("<player>", "Sends a teleport-here request to every online player on behalf of another player", "allium.tpaall.others")),
            e("jump", u("", "Teleports you to the block you are looking at")),
            e("tp", u("<player>", "Teleports you to a player"),
                    u("<player> <target>", "Teleports a player to another player", "allium.tp.others"),
                    u("<x> <y> <z> [yaw] [pitch] [world]", "Teleports you to coordinates", "allium.tp.position")),
            e("tpo", u("<player>", "Teleports you to a player, bypassing /tptoggle"),
                    u("<player> <target>", "Teleports a player to another player, bypassing /tptoggle")),
            e("tpohere", u("<player>", "Teleports a player to you, bypassing /tptoggle")),
            e("settpoffline", u("<player>", "Sends an offline player here the next time they join", "allium.tp.offline.set")),
            e("there", u("", "Teleports you to the block you are looking at"),
                    u("<players|selectors...>", "Sends players or selected entities there")),
            e("tphere", u("<player>", "Teleports a player to you"),
                    u("<players|selectors...>", "Teleports several players or selected entities to you")),
            e("repair", u("", "Repairs the item in your hand"),
                    u("all", "Repairs every damaged item in your inventory", "allium.repair.all")),
            e("speed", u("<0-10|reset>", "Sets your walk or fly speed, whichever you are using"),
                    u("<walk|fly> <0-10|reset>", "Sets your walk or fly speed"),
                    u("<walk|fly> <0-10|reset> <player>", "Sets another player's walk or fly speed", "allium.speed.others")),
            e("scale", u("<0-16>", "Sets your size"), u("<0-16> <player>", "Sets another player's size", "allium.scale.others")),
            e("coords", u("", "Shows your world, position and facing"),
                    u("<player>", "Shows another player's position", "allium.getpos.others")),
            e("compass", u("", "Shows the direction you are facing")),
            e("glow", u("<color>", "Glows in a colour"), u("rainbow", "Glows through the colours", "allium.glow.rainbow"),
                    u("off", "Stops glowing"), u("spectator", "Shows your glow only while in spectator", "allium.gamemode.spectator"),
                    u("<color|rainbow|off> <player>", "Sets another player's glow", "allium.glow.others")),
            e("spectatorglow", u("<color|rainbow|off>", "Saves a glow for spectator mode"),
                    u("reset", "Restores the permission default"),
                    u("<color|rainbow|off|reset> <player>", "Overrides another player's spectator glow", "allium.spectatorglow.others")),
            e("unrestrain", u("", "Frees every restrained player"),
                    u("<player>", "Frees one player, restrained or carried")),
            e("recipe",
                    u("", "Shows how the item you hold is made"),
                    u("<item> [number]", "Shows how an item is made; the number picks one of several recipes")),
            e("potion",
                    u("", "Lists the potion effects you can apply"),
                    u("clear", "Clears all custom effects from the held potion"),
                    u("apply", "Applies the held potion's custom effects to you", "allium.potion.apply"),
                    u("effect:<effect> power:<1-256> duration:<seconds> [splash:<true|false>]", "Adds a custom effect to the held potion")),
            e("firework",
                    u("color:<colors> [fade:<colors>] [shape:<shape>] [effect:<trail,twinkle>]", "Adds an explosion effect to the held firework"),
                    u("power <0-4>", "Sets the held firework's flight power"),
                    u("clear", "Clears all effects from the held firework"),
                    u("fire [amount|aim]", "Launches copies of the held firework", "allium.firework.fire")),
            e("smite", u("", "Strikes visual lightning where you are looking"),
                    u("<player>", "Strikes a player with visual lightning")),
            e("ping", u("", "Shows your ping"), u("<player>", "Shows another player's ping", "allium.ping.others")),
            e("ext", u("", "Puts out the fire on you"), u("<player>", "Puts out the fire on another player", "allium.ext.others")),
            e("nv", u("", "Toggles night vision"), u("<on|off>", "Turns night vision on or off"),
                    u("<on|off> <player>", "Turns night vision on or off for another player", "allium.nv.others")),
            e("more", u("", "Fills the stack in your hand"), u("<amount>", "Sets the size of the stack in your hand"),
                    u("<amount> <player>", "Sets the size of another player's held stack", "allium.more.others")),
            e("sudo", u("<player> <command>", "Makes a player run a command as if they typed it"),
                    u("<player> c:<message>", "Makes a player say a message in chat"),
                    u("* <command|c:message>", "Does it for everyone online but you", "allium.sudo.multiple")),
            e("skull", u("", "Sets the held head to your own skin or creates one"),
                    u("<owner>", "Sets the held head's owner or creates a new head"),
                    u("<owner> <player>", "Gives another player a head", "allium.skull.others")),
            e("itemdb", u("", "Inspects the item in your hand"),
                    u("<player>", "Inspects another player's held item", "allium.itemdb.others")),
            e("time", u("", "Shows the time"),
                    u("set <time> [world|*]", "Sets the time, e.g. day, night or 6000", "allium.time.set"),
                    u("add <ticks> [world|*]", "Moves the time forward", "allium.time.add"),
                    u("pause [world|*]", "Pauses or resumes the time", "allium.time.pause")),
            e("day", u("", "Sets your world to day"), u("<world|*>", "Sets a world (or every world) to day")),
            e("night", u("", "Sets your world to night"), u("<world|*>", "Sets a world (or every world) to night")),
            e("ptime",
                    u("", "Shows your client time"),
                    u("list [player|*]", "Shows client time for you or online players"),
                    u("<time|@time> [player|*]", "Sets or freezes (@) client time, e.g. day, @17:30, 4pm, 4000ticks"),
                    u("reset [player|*]", "Resets client time back to the world clock")),
            e("pweather",
                    u("", "Shows your client weather"),
                    u("list [player|*]", "Shows client weather for you or online players"),
                    u("<sun|storm> [player|*]", "Sets client weather to sun or storm"),
                    u("reset [player|*]", "Resets client weather back to the world")),
            e("enchant", u("<enchantment> <level>", "Enchants the item in your hand"),
                    u("<enchantment> 0", "Removes an enchantment from the item in your hand"),
                    u("<enchantment> <level> <player>", "Enchants another player's held item", "allium.enchant.others")),
            e("near", u("", "Lists the players near you"), u("<radius>", "Lists the players within a radius")),
            e("rtp",
                    u("", "Teleports you to a random safe spot in this world"),
                    u("<location|world>", "Teleports you to a random spot of a location or world"),
                    u("<location|world> <player>", "Sends another player to a random spot", "allium.rtp.others"),
                    u("biome <biome[,biome...]> [location]", "Teleports you to a random spot in one of those biomes", "allium.rtp.biome"),
                    u("info [location]", "Shows a location's centre, range, shape and heights"),
                    u("list", "Lists the random teleport locations"),
                    u("portal pos1", "Marks a portal's first corner at the block you look at", "allium.rtp.portal"),
                    u("portal pos2", "Marks a portal's second corner at the block you look at", "allium.rtp.portal"),
                    u("portal create <name> [location]", "Makes the marked box a portal to a random spot of a location", "allium.rtp.portal"),
                    u("portal remove <name>", "Deletes a portal", "allium.rtp.portal"),
                    u("portal list", "Lists the portals", "allium.rtp.portal")),
            e("settpr",
                    u("<location> center", "Centres the location where you stand", "allium.settpr"),
                    u("<location> minrange <blocks>", "Sets how close to the centre a spot may be", "allium.settpr"),
                    u("<location> maxrange <blocks>", "Sets how far from the centre a spot may be", "allium.settpr"),
                    u("<location> shape <square|circle>", "Searches a square or a circle", "allium.settpr"),
                    u("<location> miny <y|none>", "Sets the lowest landing height", "allium.settpr"),
                    u("<location> maxy <y|none>", "Sets the highest landing height (searches upward below it)", "allium.settpr"),
                    u("<location> world <world>", "Sets the location's world", "allium.settpr"),
                    u("<location> remove", "Deletes the location", "allium.settpr")),
            e("worth",
                    u("", "Shows what the item you hold sells for"),
                    u("hand [amount]", "Shows what the held item, or that many of it, sells for"),
                    u("<item> [amount]", "Shows what an item, or that many of it, sells for"),
                    u("inventory", "Shows what your whole inventory sells for"),
                    u("blocks", "Shows what the blocks in your inventory sell for")),
            e("sell",
                    u("hand [amount]", "Sells all items like the one you hold, or that many", "allium.sell.hand"),
                    u("<item> [amount]", "Sells all of an item, or that many (-10 keeps ten, 2s is two stacks)"),
                    u("inventory", "Sells everything sellable; repeat to confirm", "allium.sell.bulk"),
                    u("blocks", "Sells every sellable block; repeat to confirm", "allium.sell.bulk")),
            e("setworth",
                    u("<price>", "Sets the price of the item you hold", "allium.setworth"),
                    u("<item> <price>", "Sets an item's price; a negative price stops it selling", "allium.setworth")),
            e("report",
                    u("<player> <what happened>", "Reports a player to staff"),
                    u("<message>", "Reports anything else to staff")),
            e("escalate", u("<target> <reason>", "Hands an issue about a player up to senior staff")),
            e("voucher",
                    u("give <player> <voucher> [amount]", "Gives a player vouchers (a voucher is a powertool named voucher_<name>)", "allium.voucher.give"),
                    u("list", "Lists the vouchers", "allium.voucher.give"),
                    u("reload", "Reloads the powertools, vouchers included", "allium.voucher.reload")),
            e("antioch", u("", "Throws primed TNT where you are looking and announces it")),
            e("fireball",
                    u("", "Throws a fireball where you are looking"),
                    u("<type> [speed]", "Throws a fireball, arrow, skull, egg, snowball, potion, trident or other projectile"),
                    u("[type] <speed> ride", "Throws it and rides it", "allium.fireball.ride")),
            e("beezooka", u("", "Throws a bee that explodes harmlessly")),
            e("kittycannon", u("", "Throws a kitten that explodes harmlessly")),
            e("nuke",
                    u("", "Rains TNT on every player online; it breaks no blocks"),
                    u("<player...>", "Rains TNT on those players")),
            e("meteor", u("", "Choose a meteor type and power, then launch it where you aim", "allium.meteor")),
            e("explode",
                    u("[power]", "Drops an exploding fireball on you"),
                    u("<player> [power]", "Drops one on another player", "allium.explode.others")),
            e("creativemanager",
                    u("", "Opens the menu of groups and players", CM),
                    u("gui", "Opens the menu of groups and players", CM),
                    u("active", "Lists players currently or last seen in Creative mode", CM),
                    u("player <player> [edit]", "Opens a player's creative flags", CM),
                    u("player <player> list", "Lists the flags set on a player", CM),
                    u("player <player> check [flag]", "Shows whether flags apply to a player, and why", CM),
                    u("player <player> add <flag>", "Gives a player a creative flag", CM),
                    u("player <player> remove <flag>", "Removes a player's own creative flag", CM),
                    u("group <group> [edit]", "Opens a group's creative flags", CM),
                    u("group <group> list", "Lists the flags set on a group", CM),
                    u("group <group> check [flag]", "Shows whether flags apply to a group", CM),
                    u("group <group> add <flag>", "Gives a group a creative flag", CM),
                    u("group <group> remove <flag>", "Removes a creative flag from a group", CM)),
            e("powertool",
                    u("add [flags...] <action> [args...]", "Adds an action to the item in your hand", PT_EDIT),
                    u("set <index> [flags...] <action> [args...]", "Replaces action number <index> on a trigger", PT_EDIT),
                    u("remove [trigger] [index]", "Removes one action, or every action on a trigger", PT_EDIT),
                    u("clear", "Removes every action from the item in your hand"),
                    u("cooldown [--t <trigger>] <duration> [--scope player|item|global]", "Sets a trigger's cooldown", PT_EDIT),
                    u("perm [--t <trigger>] <permission|none>", "Sets the permission needed to use the tool or a trigger", PT_EDIT),
                    u("uses <max|unlimited> [--consume true|false] [--recharge <duration>]", "Limits uses, with optional consume and recharge", PT_EDIT),
                    u("cancel [--t <trigger>] <true|false>", "Cancels or allows the normal click action", PT_EDIT),
                    u("sneak [--t <trigger>] <any|require|disallow>", "Requires or forbids sneaking", PT_EDIT),
                    u("hand [--t <trigger>] <main|off|both>", "Chooses which hand the tool works in", PT_EDIT),
                    u("fish [--t on-fish] <any|state...>", "Picks the fishing rod states an on-fish trigger fires on", PT_EDIT),
                    u("info [tool]", "Shows the item in your hand or a saved tool"),
                    u("save <name> [--overwrite]", "Saves the item in your hand to tools/<name>.yml", PT_SAVE),
                    u("delete <name>", "Deletes a saved tool", PT_SAVE),
                    u("enable <tool>", "Turns a tool on"),
                    u("disable <tool>", "Turns a tool off"),
                    u("bind <name>", "Puts a saved tool's actions on the item in your hand", "allium.powertool.bind"),
                    u("get <item> [amount]", "Gives you a saved tool", PT_GIVE),
                    u("give <player> <item> [amount]", "Gives a player a saved tool", PT_GIVE),
                    u("list [filter]", "Lists tools and whether they are on"),
                    u("toggle", "Turns powertools on or off for yourself", "allium.powertool.toggle"),
                    u("reload", "Reloads every tool and the powertools settings", "allium.powertool.reload"),
                    u("help <triggers|actions|placeholders>", "Lists the triggers, actions or placeholders you can use")),
            e("afk", u("", "Toggles your AFK status"), u("<message>", "Goes AFK with a message", "allium.afk.message")),
            e("playtime", u("", "Shows how long you have played and when you first joined"),
                    u("<player>", "Shows another player's playtime", "allium.playtime.others")),
            e("restore", u("", "Browses your inventory snapshots"),
                    u("<player>", "Browses another player's inventory snapshots", "allium.restore.others")),
            e("rename", u("<name>", "Renames the item in your hand; colors and gradients work"),
                    u("clear", "Removes the custom name from the item in your hand")),
            e("lore", u("add <text>", "Adds a line to the lore of the item in your hand"),
                    u("set <line> <text>", "Replaces a lore line"),
                    u("insert <line> <text>", "Inserts a lore line before another"),
                    u("remove <line>", "Removes a lore line"),
                    u("clear", "Removes all lore"),
                    u("copy", "Copies the lore of the item in your hand"),
                    u("paste", "Replaces the lore of the item in your hand with the copied lore")),
            e("xp", u("", "Shows your experience"),
                    u("<player>", "Shows another player's experience", "allium.xp.others"),
                    u("give <player> <amount>[L]", "Gives experience points, or levels with L (e.g. 5L)", "allium.xp.give"),
                    u("take <player> <amount>[L]", "Takes experience points, or levels with L", "allium.xp.take"),
                    u("set <player> <amount>[L]", "Sets experience points, or levels with L", "allium.xp.set"),
                    u("reset <player>", "Removes all of a player's experience", "allium.xp.set")),
            e("info", u("", "Shows the server info pages"),
                    u("<chapter> [page]", "Shows a chapter of the info pages")),
            e("inform", u("", "Shows your own info pages"),
                    u("<player> [chapter] [page]", "Shows a player their info pages")),
            e("customtext", u("", "Shows the custom text index"),
                    u("<section> [page]", "Shows a section of the custom text")),
            e("motd", u("", "Shows the message of the day"),
                    u("<section> [page]", "Shows a section of the message of the day")),
            e("broadcast", u("<message>", "Sends a message to everyone online; colours and click tags work")),
            e("broadcasts", u("", "Shows the timed broadcasts and their settings"),
                    u("send <name>", "Sends one broadcast now"),
                    u("next", "Sends the next broadcast in the rotation now")),
            e("rules", u("", "Shows the server rules"),
                    u("<chapter> [page]", "Shows a chapter of the rules")),
            e("tpall", u("", "Teleports all online players to you, bypassing /tptoggle"),
                    u("<player>", "Teleports all online players to another player, bypassing /tptoggle")),
            e("spawnmob", u("<mob>[:data] [amount]", "Spawns mobs where you are looking"),
                    u("<mob>[:data],<mount>[:data] [amount]", "Spawns stacked mobs", "allium.spawnmob.stack"),
                    u("<mob>[:data] <amount> <player>", "Spawns mobs at another player", "allium.spawnmob.others")));

    /** The hand-written usage lines for a command family, or none. */
    public static List<CommandUsage> of(String command) {
        if (command == null) {
            return List.of();
        }
        return USAGES.getOrDefault(command.toLowerCase(Locale.ROOT), List.of());
    }

    /**
     * The lines a usage card shows for {@code spec}. A command that reported a narrower usage
     * ({@code /allium hide group <name> ...}) sees only the lines sharing its leading subcommand
     * words, when there are any. Without hand-written lines the subcommand usages, then the
     * reported usage, are shown without descriptions.
     */
    public static List<CommandUsage> select(CommandSpec spec, String requestedUsage) {
        List<CommandUsage> listed = of(spec.canonicalName());
        if (listed.isEmpty()) {
            listed = fromChildren(spec);
        }
        if (listed.isEmpty()) {
            return derive(requestedUsage == null || requestedUsage.isBlank() ? spec.selfUsage() : requestedUsage);
        }
        if (requestedUsage != null && !requestedUsage.equals(spec.selfUsage())) {
            // A command that reported one exact form (the console's /heal <player>) gets just that line.
            String wanted = afterLabel(firstAlternative(requestedUsage));
            List<CommandUsage> exact = listed.stream().filter(u -> u.syntax().equalsIgnoreCase(wanted)).toList();
            if (!exact.isEmpty()) {
                return exact;
            }
        }
        List<CommandUsage> narrowed = narrow(listed, requestedUsage);
        return narrowed.isEmpty() ? listed : narrowed;
    }

    /** The command a usage string names ({@code give} for {@code /give <player>}), lower-cased, or null. */
    public static String commandOf(String usage) {
        if (usage == null) {
            return null;
        }
        String trimmed = usage.trim();
        if (!trimmed.startsWith("/") || trimmed.length() < 2) {
            return null;
        }
        int space = trimmed.indexOf(' ');
        String command = (space < 0 ? trimmed.substring(1) : trimmed.substring(1, space)).toLowerCase(Locale.ROOT);
        return command.substring(command.lastIndexOf(':') + 1);
    }

    /** Lines sharing the requested usage's leading subcommand words; empty when it has none or none match. */
    static List<CommandUsage> narrow(List<CommandUsage> usages, String requestedUsage) {
        List<String> wanted = requestedLiterals(requestedUsage);
        if (wanted.isEmpty()) {
            return List.of();
        }
        List<CommandUsage> out = new ArrayList<>();
        for (CommandUsage usage : usages) {
            List<String> literals = usage.literalPrefix();
            if (literals.size() >= wanted.size() && literals.subList(0, wanted.size()).equals(wanted)) {
                out.add(usage);
            }
        }
        return out;
    }

    /** {@code /allium hide group <name>} gives {@code [hide, group]}: the words after the label up to the first argument. */
    static List<String> requestedLiterals(String requestedUsage) {
        List<String> tokens = CommandUsage.tokens(firstAlternative(requestedUsage));
        List<String> out = new ArrayList<>();
        for (int i = 1; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (CommandUsage.isArgument(token) || token.contains("|")) {
                break;
            }
            out.add(token.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** Each alternative of a reported usage ({@code /tp <player> | /tp <x> <y> <z>}) as a line without a description. */
    public static List<CommandUsage> derive(String usage) {
        List<CommandUsage> out = new ArrayList<>();
        if (usage == null) {
            return out;
        }
        for (String alternative : usage.split(" \\| ")) {
            out.add(CommandUsage.of(afterLabel(alternative), ""));
        }
        return out;
    }

    private static List<CommandUsage> fromChildren(CommandSpec spec) {
        List<CommandUsage> out = new ArrayList<>();
        for (CommandNodeSpec child : spec.children()) {
            if (child.usage() != null && !child.usage().isBlank()) {
                out.add(CommandUsage.of(afterLabel(child.usage()), "", child.permissionNode()));
            }
        }
        return out;
    }

    private static String firstAlternative(String usage) {
        if (usage == null) {
            return "";
        }
        int bar = usage.indexOf(" | ");
        return bar < 0 ? usage : usage.substring(0, bar);
    }

    /** {@code /gamemode <mode> [player]} becomes {@code <mode> [player]}. */
    static String afterLabel(String usage) {
        String trimmed = usage == null ? "" : usage.trim();
        if (!trimmed.startsWith("/")) {
            return trimmed;
        }
        int space = trimmed.indexOf(' ');
        return space < 0 ? "" : trimmed.substring(space + 1).trim();
    }
}
