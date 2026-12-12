package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeMessageSounds;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.Map;
import java.util.HashSet;
import java.util.Arrays;
import java.util.UUID;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.line;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * A player's own settings on native Fabric and NeoForge: {@code /toggles} ({@code /settings}) lists
 * teleport requests, private messages and payments with clickable switches, {@code /toggle <setting>
 * [on|off]} changes one, {@code /messagesounds} ({@code /msounds}, {@code /mfx}) sets how loud message
 * sounds play, and {@code /socialspy} lets operators read private messages between other players.
 */
public final class NativePreferenceCommands {
    /** A row of {@code /toggles}: its {@code /toggle} key, title and the command that changes it. */
    private enum Setting {
        TPA("Teleport requests", "tptoggle"),
        MSG("Private messages", "msgtoggle"),
        PAY("Incoming payments", "paytoggle"),
        PVP("PvP", "pvp"),
        BROADCAST("Timed broadcasts", null);

        final String title;
        final String command;

        Setting(String title, String command) {
            this.title = title;
            this.command = command;
        }

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private NativePreferenceCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onOff) {
        LiteralArgumentBuilder<S> toggles = LiteralArgumentBuilder.<S>literal("allium:toggles")
                .requires(source -> canManageSettings(platform, source))
                .executes(ctx -> showToggles(dispatcher, platform, ctx.getSource()));
        NativeCommandTree.register(dispatcher, toggles, "toggles", "settings");

        SuggestionProvider<S> settingKeys = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (Setting setting : Setting.values()) {
                if (setting.key().startsWith(typed) && allowed(dispatcher, platform, ctx.getSource(), setting)) {
                    builder.suggest(setting.key());
                }
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> toggle = LiteralArgumentBuilder.<S>literal("allium:toggle")
                .requires(source -> canManageSettings(platform, source))
                .then(RequiredArgumentBuilder.<S, String>argument("setting", StringArgumentType.word())
                        .suggests(settingKeys)
                        .executes(ctx -> toggle(dispatcher, platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "setting"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    Setting setting = findSetting(StringArgumentType.getString(ctx, "setting"));
                                    return setting != null && allowed(dispatcher, platform, ctx.getSource(), setting)
                                            ? onOff.getSuggestions(ctx, builder) : builder.buildFuture();
                                })
                                .executes(ctx -> toggle(dispatcher, platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "setting"),
                                        StringArgumentType.getString(ctx, "state")))));
        NativeCommandTree.register(dispatcher, toggle, "toggle");

        LiteralArgumentBuilder<S> sounds = LiteralArgumentBuilder.<S>literal("allium:messagesounds")
                .executes(ctx -> soundStatus(platform, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("volume")
                        .then(RequiredArgumentBuilder.<S, String>argument("volume", StringArgumentType.word())
                                .executes(ctx -> soundVolume(platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "volume")))))
                .then(LiteralArgumentBuilder.<S>literal("toggle")
                        .executes(ctx -> soundToggle(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("reset")
                        .executes(ctx -> soundReset(platform, ctx.getSource())));
        NativeCommandTree.register(dispatcher, sounds, "messagesounds", "msounds", "mfx");

        LiteralArgumentBuilder<S> socialSpy = LiteralArgumentBuilder.<S>literal("allium:socialspy")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> socialSpy(platform, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests(onOff)
                        .executes(ctx -> socialSpy(platform, ctx.getSource(), StringArgumentType.getString(ctx, "state"))));
        NativeCommandTree.register(dispatcher, socialSpy, "socialspy");

        LiteralArgumentBuilder<S> pvp = LiteralArgumentBuilder.<S>literal("allium:pvp")
                .executes(ctx -> pvp(platform, ctx.getSource(), null, null))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests(onOff)
                        .executes(ctx -> pvp(platform, ctx.getSource(), StringArgumentType.getString(ctx, "state"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.gamemasterRequirement())
                                .executes(ctx -> pvp(platform, ctx.getSource(), StringArgumentType.getString(ctx, "state"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, pvp, "pvp");

        LiteralArgumentBuilder<S> commandSpy = LiteralArgumentBuilder.<S>literal("allium:commandspy")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> commandSpy(platform, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("state", StringArgumentType.word())
                        .suggests(onOff)
                        .executes(ctx -> commandSpy(platform, ctx.getSource(), StringArgumentType.getString(ctx, "state"))));
        NativeCommandTree.register(dispatcher, commandSpy, "commandspy", "cmdspy", "cspy");
    }

    // -- /toggles, /toggle --------------------------------------------------------------------------

    private static <S, P> boolean canManageSettings(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        return player == null || NativePermissions.has(platform.id(player), "allium.toggles", true);
    }

    private static <S, P> boolean allowed(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, Setting setting) {
        P player = platform.playerOrNull(source);
        if (player == null) return false;
        UUID id = platform.id(player);
        if (!NativePermissions.has(id, "allium.toggle." + setting.key(), true)) return false;
        if (setting == Setting.BROADCAST) {
            return platform.config(source).raw().getBoolean("modules.preferences", true) && NativeTextCommands.canReceiveBroadcasts(id);
        }
        varCommandNode: {
            com.mojang.brigadier.tree.CommandNode<S> command = dispatcher.getRoot().getChild("allium:" + setting.command);
            return command != null && command.canUse(source) && NativePermissions.has(id, "allium." + setting.command, true);
        }
    }

    private static Setting findSetting(String key) {
        for (Setting setting : Setting.values()) {
            if (setting.key().equalsIgnoreCase(key)) return setting;
        }
        return null;
    }

    private static <S, P> int showToggles(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        UUID id = platform.id(player);
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        NativeEconomy economy = new NativeEconomy(platform.dataDirectory(source));
        NativeConfig config = platform.config(source);
        line(platform, source, config.format("preferences.toggles.header", "&dPlayer settings"));
        for (Setting setting : Setting.values()) {
            if (!allowed(dispatcher, platform, source, setting)) continue;
            Boolean on;
            switch (setting) {
                case TPA: on = settings.get(id, NativeSettings.Toggle.TPA); break;
                case MSG: on = settings.get(id, NativeSettings.Toggle.MSG); break;
                case PVP: on = settings.get(id, NativeSettings.Toggle.PVP); break;
                case BROADCAST: on = settings.broadcasts(config.raw().getBoolean("preferences.defaults.receive-broadcasts", true))
                        .flatMap(saved -> saved.enabled(id)).orElse(null); break;
                default: on = economy.acceptsPayments(id);
            }
            String title = config.format("preferences.toggles." + setting.key(), "&f" + setting.title);
            if (on == null) {
                line(platform, source, title + " " + config.format("preferences.toggles.status-unavailable", "&7[Unavailable]"));
                continue;
            }
            String switchTo = on ? "off" : "on";
            String button = config.format(on ? "preferences.toggles.status-on" : "preferences.toggles.status-off", on ? "&a[On]" : "&c[Off]");
            String help = config.format("preferences.toggles." + setting.key() + "-help", "&7Click to change this setting.");
            line(platform, source, NativeText.of(title + " ").append(button,
                    "/allium:toggle " + setting.key() + " " + switchTo, true, help));
        }
        return 1;
    }

    private static <S, P> int toggle(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source,
                                     String key, String state) throws CommandSyntaxException {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        Setting chosen = findSetting(key);
        if (chosen == null || state != null && !"on".equalsIgnoreCase(state) && !"off".equalsIgnoreCase(state)) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/toggle <setting> [on|off]");
            return 0;
        }
        if (!allowed(dispatcher, platform, source, chosen)) {
            say(platform, source, "error.no-permission", "{prefix} &cYou cannot change that setting.", "{cmd}", "toggle " + chosen.key());
            return 0;
        }
        if (chosen == Setting.BROADCAST) {
            return toggleBroadcast(platform, source, platform.id(player), state == null ? null : "on".equalsIgnoreCase(state));
        }
        String command = "allium:" + chosen.command + (state == null ? "" : " " + state.toLowerCase(Locale.ROOT));
        return dispatcher.execute(command, source);
    }

    private static <S, P> int toggleBroadcast(NativePlatform<S, P> platform, S source, UUID player, Boolean requested) {
        NativeConfig config = platform.config(source);
        boolean fallback = config.raw().getBoolean("preferences.defaults.receive-broadcasts", true);
        Boolean saved = new NativeSettings(platform.dataDirectory(source)).changeBroadcasts(player, fallback, requested).orElse(null);
        if (saved == null) {
            say(platform, source, "preferences.toggles.failed", "{prefix} &cYour setting could not be saved.");
            return 0;
        }
        String label = config.format("preferences.toggles.broadcast", "&fTimed broadcasts");
        say(platform, source, saved ? "preferences.toggles.enabled" : "preferences.toggles.disabled",
                saved ? "{prefix} &f{setting} &aenabled." : "{prefix} &f{setting} &cdisabled.", "{setting}", label);
        return 1;
    }

    // -- /messagesounds -----------------------------------------------------------------------------

    private static <S, P> int soundStatus(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeMessageSounds sounds = new NativeMessageSounds(platform.dataDirectory(source));
        double fallback = platform.config(source).messageSoundFallback();
        UUID id = platform.id(player);
        Double own = sounds.override(id);
        double effective = own != null ? own : fallback;
        if (effective <= 0D && own != null) {
            Double restore = sounds.restore(id);
            double back = restore != null && restore > 0D ? restore : fallback;
            say(platform, source, "messaging.sounds.status-muted",
                    "{prefix} &7Message sounds are &cmuted&7. &f/mfx toggle &7turns them back on at &f{volume}&7.",
                    "{volume}", NativeMessageSounds.format(back));
        } else if (own != null) {
            say(platform, source, "messaging.sounds.status-override",
                    "{prefix} &7Message sound volume: &f{volume} &7(your setting).", "{volume}", NativeMessageSounds.format(effective));
        } else {
            say(platform, source, "messaging.sounds.status-default",
                    "{prefix} &7Message sound volume: &f{volume} &7(the server default).", "{volume}", NativeMessageSounds.format(effective));
        }
        say(platform, source, "messaging.sounds.usage",
                "{prefix} &7Use &f/mfx volume <0-1>&7, &f/mfx toggle &7or &f/mfx reset&7.");
        return 1;
    }

    private static <S, P> int soundVolume(NativePlatform<S, P> platform, S source, String raw) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        Double volume = NativeMessageSounds.parseVolume(raw);
        if (volume == null) {
            String shown = raw.length() > 16 ? raw.substring(0, 16) + "…" : raw;
            say(platform, source, "messaging.sounds.volume-invalid",
                    "{prefix} &c'{input}' is not a volume from 0 to 1; nothing changed.", "{input}", shown);
            return 0;
        }
        if (!new NativeMessageSounds(platform.dataDirectory(source)).setVolume(platform.id(player), volume)) {
            return saveFailed(platform, source);
        }
        if (volume == 0D) {
            say(platform, source, "messaging.sounds.muted", "{prefix} &cMessage sounds muted. &7/mfx toggle turns them back on.");
        } else {
            say(platform, source, "messaging.sounds.volume-set", "{prefix} &aMessage sound volume set to &f{volume}&a.",
                    "{volume}", NativeMessageSounds.format(volume));
        }
        return 1;
    }

    private static <S, P> int soundToggle(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeMessageSounds sounds = new NativeMessageSounds(platform.dataDirectory(source));
        double fallback = platform.config(source).messageSoundFallback();
        UUID id = platform.id(player);
        Double before = sounds.restore(id);
        NativeMessageSounds.Outcome outcome = sounds.toggle(id, fallback);
        if (outcome == null) return saveFailed(platform, source);
        switch (outcome) {
            case MUTED:
                say(platform, source, "messaging.sounds.muted", "{prefix} &cMessage sounds muted. &7/mfx toggle turns them back on.");
                break;
            case RESTORED:
                say(platform, source, "messaging.sounds.restored", "{prefix} &aMessage sounds are back on at &f{volume}&a.",
                        "{volume}", NativeMessageSounds.format(before == null ? fallback : before));
                break;
            case FALLBACK:
                say(platform, source, "messaging.sounds.fallback",
                        "{prefix} &aMessage sounds are back on at the server default, &f{volume}&a.",
                        "{volume}", NativeMessageSounds.format(fallback));
                break;
            default:
                say(platform, source, "messaging.sounds.fallback-silent",
                        "{prefix} &cThe server default volume is 0, so message sounds stay muted. &7Use &f/mfx volume <0-1>&7.");
        }
        return 1;
    }

    private static <S, P> int soundReset(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        if (!new NativeMessageSounds(platform.dataDirectory(source)).reset(platform.id(player))) return saveFailed(platform, source);
        say(platform, source, "messaging.sounds.reset", "{prefix} &aYou now follow the server's message sound volume, &f{volume}&a.",
                "{volume}", NativeMessageSounds.format(platform.config(source).messageSoundFallback()));
        return 1;
    }

    private static <S, P> int saveFailed(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.setting-save-failed", "{prefix} &cYour setting could not be saved.");
        return 0;
    }

    // -- /socialspy ---------------------------------------------------------------------------------

    private static <S, P> int socialSpy(NativePlatform<S, P> platform, S source, String state) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        UUID id = platform.id(player);
        boolean next;
        if (state == null) next = !settings.get(id, NativeSettings.Toggle.SOCIAL_SPY);
        else if ("on".equalsIgnoreCase(state)) next = true;
        else if ("off".equalsIgnoreCase(state)) next = false;
        else {
            say(platform, source, "error.on-off", "{prefix} &cUse &fon &cor &foff&c.");
            return 0;
        }
        if (!settings.set(id, NativeSettings.Toggle.SOCIAL_SPY, next)) {
            say(platform, source, "messaging.socialspy.save-failed",
                    "{prefix} &cYour social spy setting could not be saved; the change was undone.");
            return 0;
        }
        if (next) say(platform, source, "messaging.socialspy.on", "{prefix} &aSocial spy enabled.");
        else say(platform, source, "messaging.socialspy.off", "{prefix} &7Social spy disabled.");
        return 1;
    }

    /**
     * Shows a delivered private message to every online operator with social spy on, other than the
     * two players in it. Console messages have no sender to spy on.
     */
    static <S, P> void showToSpies(NativePlatform<S, P> platform, S source, P sender, P recipient, String body) {
        if (sender == null || recipient == null) return;
        UUID senderId = platform.id(sender);
        UUID recipientId = platform.id(recipient);
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        String text = null;
        for (P spy : platform.onlinePlayers(source)) {
            UUID spyId = platform.id(spy);
            if (spyId.equals(senderId) || spyId.equals(recipientId)) continue;
            if (!platform.isGamemasterPlayer(spy) || !settings.get(spyId, NativeSettings.Toggle.SOCIAL_SPY)) continue;
            if (text == null) {
                text = NativeMessages.text(platform, source, "messaging.socialspy.message",
                        "&8[Spy] &7[&f{sender} &7→ &f{recipient}&7] &f{message}",
                        "{sender}", platform.name(sender), "{recipient}", platform.name(recipient), "{message}", body);
            }
            platform.send(spy, text);
        }
    }

    // -- /pvp [on|off] [player] ---------------------------------------------------------------------

    /** Last time each attacker was told a hit was refused, so a flurry of blows sends one line a second. */
    private static final Map<UUID, Long> PVP_WARNED = new ConcurrentHashMap<UUID, Long>();

    private static <S, P> int pvp(NativePlatform<S, P> platform, S source, String state, String name) {
        P target = name == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, name);
        if (target == null) return 0;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        UUID id = platform.id(target);
        boolean next;
        if (state == null) next = !settings.get(id, NativeSettings.Toggle.PVP);
        else if ("on".equalsIgnoreCase(state)) next = true;
        else if ("off".equalsIgnoreCase(state)) next = false;
        else {
            say(platform, source, "error.on-off", "{prefix} &cUse &fon &cor &foff&c.");
            return 0;
        }
        if (!settings.set(id, NativeSettings.Toggle.PVP, next)) {
            say(platform, source, "pvp.toggle.disabled", "{prefix} &cPvP preferences are disabled on this server.");
            return 0;
        }
        P sender = platform.playerOrNull(source);
        if (sender != null && platform.id(sender).equals(id)) {
            if (next) say(platform, source, "pvp.toggle.on", "{prefix} &aPvP is now enabled for you.");
            else say(platform, source, "pvp.toggle.off", "{prefix} &cPvP is now disabled for you.");
        } else {
            if (next) say(platform, source, "pvp.toggle.other-on", "{prefix} &aPvP is now enabled for &f{player}&a.", "{player}", platform.name(target));
            else say(platform, source, "pvp.toggle.other-off", "{prefix} &cPvP is now disabled for &f{player}&c.", "{player}", platform.name(target));
            if (next) tell(platform, source, target, "pvp.toggle.on", "{prefix} &aPvP is now enabled for you.");
            else tell(platform, source, target, "pvp.toggle.off", "{prefix} &cPvP is now disabled for you.");
        }
        return 1;
    }

    /**
     * Whether a hit by {@code attacker} on {@code victim} is refused because either has PvP off; the
     * attacker is told why, at most once a second.
     */
    public static <S, P> boolean refusesPvp(NativePlatform<S, P> platform, S source, P attacker, P victim) {
        UUID attackerId = platform.id(attacker);
        UUID victimId = platform.id(victim);
        if (attackerId.equals(victimId)) return false;
        NativeSettings settings = new NativeSettings(platform.dataDirectory(source));
        boolean attackerOn = settings.get(attackerId, NativeSettings.Toggle.PVP);
        boolean victimOn = settings.get(victimId, NativeSettings.Toggle.PVP);
        if (attackerOn && victimOn) return false;
        long now = System.currentTimeMillis();
        Long last = PVP_WARNED.get(attackerId);
        if (last == null || now - last >= 1000L) {
            PVP_WARNED.put(attackerId, now);
            if (!attackerOn) {
                tell(platform, source, attacker, "pvp.blocked.self", "{prefix} &cYou have PvP disabled. Use &f/pvp on &cto enable it.");
            } else {
                tell(platform, source, attacker, "pvp.blocked.target", "{prefix} &c{player} &ehas PvP disabled.",
                        "{player}", platform.name(victim));
            }
        }
        return true;
    }

    // -- /commandspy [on|off] -----------------------------------------------------------------------

    /** Operators watching other players' commands; for this session only, as on Paper. */
    private static final Set<UUID> COMMAND_SPIES = ConcurrentHashMap.newKeySet();
    /** Login and password commands, never shown to spies. */
    static final Set<String> SENSITIVE_COMMANDS = new HashSet<String>(Arrays.asList(
            "login", "l", "register", "reg", "changepassword", "changepass", "cp", "email", "2fa", "auth"));

    private static <S, P> int commandSpy(NativePlatform<S, P> platform, S source, String state) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        UUID id = platform.id(player);
        boolean next;
        if (state == null) next = !COMMAND_SPIES.contains(id);
        else if ("on".equalsIgnoreCase(state)) next = true;
        else if ("off".equalsIgnoreCase(state)) next = false;
        else {
            say(platform, source, "error.on-off", "{prefix} &cUse &fon &cor &foff&c.");
            return 0;
        }
        if (next) {
            COMMAND_SPIES.add(id);
            say(platform, source, "chat.commandspy-on", "{prefix} &aCommand spy enabled.");
        } else {
            COMMAND_SPIES.remove(id);
            say(platform, source, "chat.commandspy-off", "{prefix} &7Command spy disabled.");
        }
        return 1;
    }

    /** Forgets a player's command spy and PvP warning when they leave. */
    public static void forget(UUID player) {
        COMMAND_SPIES.remove(player);
        PVP_WARNED.remove(player);
    }

    /**
     * Shows a command {@code actor} ran to every online operator spying on commands, other than the
     * actor. Login commands and {@code moderation.commandspy.ignored-commands} are never shown.
     */
    public static <S, P> void showCommandToSpies(NativePlatform<S, P> platform, S source, P actor, String input) {
        if (COMMAND_SPIES.isEmpty() || actor == null || input == null) return;
        String command = input.startsWith("/") ? input.substring(1).trim() : input.trim();
        if (command.isEmpty()) return;
        int space = command.indexOf(' ');
        String label = (space >= 0 ? command.substring(0, space) : command).toLowerCase(Locale.ROOT);
        String base = label.substring(label.lastIndexOf(':') + 1);
        if (SENSITIVE_COMMANDS.contains(base)) return;
        for (String ignored : platform.config(source).raw().getStringList("moderation.commandspy.ignored-commands")) {
            if (ignored != null && ignored.equalsIgnoreCase(base)) return;
        }
        UUID actorId = platform.id(actor);
        String line = null;
        for (P spy : platform.onlinePlayers(source)) {
            UUID spyId = platform.id(spy);
            if (spyId.equals(actorId) || !COMMAND_SPIES.contains(spyId) || !platform.isGamemasterPlayer(spy)) continue;
            if (line == null) {
                line = NativeMessages.text(platform, source, "chat.commandspy-format", "&8[CmdSpy] &f{player}&7: &e{command}",
                        "{player}", platform.name(actor), "{command}", "/" + command.replace('\u00a7', '&'));
            }
            platform.send(spy, line);
        }
    }
}
