package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeServerAccess;
import codes.castled.allium.portable.NativeYaml;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /lockdown [on|off] [reason]} and {@code /maintenance [on|off] [reason]} on Fabric and
 * NeoForge. With no arguments each turns its mode on, or off when it is on; a reason without
 * {@code on} also turns it on. The loader refuses players with {@link #refusal} before they join.
 */
public final class NativeAccessCommands {
    private static final Map<Path, NativeServerAccess> STATES = new ConcurrentHashMap<Path, NativeServerAccess>();

    private NativeAccessCommands() {}

    /** The lockdown and maintenance state kept in {@code dataDirectory}, read once per server. */
    public static NativeServerAccess state(Path dataDirectory) {
        Path key = dataDirectory.toAbsolutePath().normalize();
        NativeServerAccess state = STATES.get(key);
        if (state != null) return state;
        NativeServerAccess loaded = new NativeServerAccess(dataDirectory);
        NativeServerAccess raced = STATES.putIfAbsent(key, loaded);
        if (raced != null) return raced;
        if (loaded.problem() != null) System.err.println("[Allium] " + loaded.problem());
        for (NativeServerAccess.Mode mode : NativeServerAccess.Mode.values()) {
            NativeServerAccess.Active on = loaded.active(mode);
            if (on != null) {
                System.out.println("[Allium] " + NativeServerAccess.title(mode) + " is still on (turned on by " + on.by
                        + "); /" + mode.key() + " off ends it.");
            }
        }
        return loaded;
    }

    /**
     * The disconnect text (legacy colours) for a player joining while lockdown or maintenance
     * keeps them out, or null when they may join. {@code operator} is their operator status.
     */
    public static String refusal(Path dataDirectory, NativeConfig config, final UUID id, String name, boolean operator) {
        NativeServerAccess access = state(dataDirectory);
        NativeYaml yaml = config.raw();
        NativeServerAccess.Mode mode = access.refusal(yaml, id, name, operator, new NativeServerAccess.Permissions() {
            @Override
            public boolean has(String permission, boolean fallback) {
                return NativePermissions.has(id, permission, fallback);
            }
        });
        return mode == null ? null : NativeConfig.formatColors(access.text(yaml, mode));
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        if (!platform.supportsLoginGate()) return;
        // Say at startup when a mode is still on from before the restart.
        state(platform.dataDirectory(null));
        for (final NativeServerAccess.Mode mode : NativeServerAccess.Mode.values()) {
            LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + mode.key())
                    .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, mode.permission())))
                    .executes(ctx -> run(platform, ctx.getSource(), mode, ""))
                    .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                            .suggests((ctx, builder) -> {
                                String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                                for (String word : new String[]{"on", "off"}) {
                                    if (word.startsWith(typed)) builder.suggest(word);
                                }
                                return builder.buildFuture();
                            })
                            .executes(ctx -> run(platform, ctx.getSource(), mode, StringArgumentType.getString(ctx, "arguments"))));
            NativeCommandTree.register(dispatcher, root, mode.key());
        }
    }

    /** What the arguments ask for: on (with a reason, or null for the default) or off; null for {@code off} with more words. */
    static final class Request {
        final boolean on;
        final String reason;

        Request(boolean on, String reason) {
            this.on = on;
            this.reason = reason;
        }
    }

    static Request parse(String arguments, boolean currentlyOn) {
        String trimmed = arguments == null ? "" : arguments.trim();
        if (trimmed.isEmpty()) return new Request(!currentlyOn, null);
        String[] words = trimmed.split("\\s+", 2);
        String first = words[0].toLowerCase(Locale.ROOT);
        if (first.equals("off")) return words.length == 1 ? new Request(false, null) : null;
        String reason = first.equals("on") ? (words.length == 1 ? "" : words[1].trim()) : trimmed;
        return new Request(true, reason.isEmpty() ? null : reason);
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, NativeServerAccess.Mode mode, String arguments) {
        Path folder = platform.dataDirectory(source);
        NativeServerAccess access = state(folder);
        Request request = parse(arguments, access.active(mode) != null);
        if (request == null) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/" + mode.key() + " [on|off] [reason]");
            return 0;
        }
        P self = platform.playerOrNull(source);
        String actor = self == null ? "Console" : platform.name(self);
        boolean lockdown = mode == NativeServerAccess.Mode.LOCKDOWN;
        try {
            if (!request.on) {
                boolean was = access.turnOff(mode);
                if (was) {
                    say(platform, source, "moderation." + mode.key() + ".off", lockdown
                            ? "{prefix} &aLockdown is off; everyone may join again."
                            : "{prefix} &aMaintenance is over; everyone may join again.");
                    System.out.println("[Allium] " + actor + " turned " + mode.key() + " off.");
                } else {
                    say(platform, source, "moderation." + mode.key() + ".already-off", lockdown
                            ? "{prefix} &7Lockdown is not on." : "{prefix} &7Maintenance is not on.");
                }
                return was ? 1 : 0;
            }
            access.turnOn(mode, request.reason, actor, System.currentTimeMillis());
        } catch (IOException failed) {
            System.err.println("[Allium] Could not save " + NativeServerAccess.STATE_FILE + ": " + failed.getMessage());
            say(platform, source, "moderation.server-access.save-failed",
                    "{prefix} &cCould not save that to server-access.yml, so it lasts only until the server stops.");
            if (!request.on) return 0;
        }
        NativeConfig config = platform.config(source);
        String text = access.text(config.raw(), mode);
        say(platform, source, "moderation." + mode.key() + ".on",
                "{prefix} &a" + NativeServerAccess.title(mode) + " is on. Players without &f{permission} &aor a place in the allowed list see: &f{message}",
                "{message}", text, "{permission}", mode.bypassPermission());
        int kicked = 0;
        if (NativeServerAccess.Settings.read(config.raw(), mode).kickOnline) {
            String shown = NativeConfig.formatColors(text);
            List<P> leaving = new ArrayList<P>();
            for (P online : platform.onlinePlayers(source)) {
                final UUID id = platform.id(online);
                boolean operator = platform.isGamemasterPlayer(online);
                if (!access.mayStay(config.raw(), mode, id, platform.name(online), operator, new NativeServerAccess.Permissions() {
                    @Override
                    public boolean has(String permission, boolean fallback) {
                        return NativePermissions.has(id, permission, fallback);
                    }
                })) leaving.add(online);
            }
            for (P online : leaving) platform.kick(online, shown);
            kicked = leaving.size();
            if (kicked > 0) {
                say(platform, source, "moderation.server-access.kicked",
                        "{prefix} &7Disconnected &f{count} &7online players who cannot stay.", "{count}", Integer.toString(kicked));
            }
        }
        System.out.println("[Allium] " + actor + " turned " + mode.key() + " on" + (request.reason == null ? "" : ": " + request.reason)
                + (kicked > 0 ? " (" + kicked + " disconnected)" : "") + ".");
        return 1;
    }
}
