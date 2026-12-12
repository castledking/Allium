package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.PlayerNameSearch;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Essentials-style gameplay commands for native Fabric and NeoForge, all for operators (permission
 * level 2), as their Bukkit permissions default to op: {@code /top}, {@code /bottom}, {@code /jump},
 * {@code /tppos}, {@code /god}, {@code /speed}, {@code /ext}, {@code /burn}, {@code /hat},
 * {@code /repair}, {@code /nv}, {@code /enderchest}, the crafting-station menus, {@code /disposal}
 * and {@code /clearchat}. A loader that cannot do one says so instead of failing.
 */
public final class NativeGameplayCommands {
    /** How far {@code /jump} looks for a block. */
    static final int JUMP_REACH = 160;
    static final int CLEAR_LINES = 100;

    private NativeGameplayCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       TeleportRequests teleports, SuggestionProvider<S> onlinePlayers) {
        registerTeleports(dispatcher, platform, teleports);
        registerPlayerToggles(dispatcher, platform, onlinePlayers);
        registerItems(dispatcher, platform);
        registerMenus(dispatcher, platform, onlinePlayers);

        LiteralArgumentBuilder<S> clearChat = LiteralArgumentBuilder.<S>literal("allium:clearchat")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> clearChat(platform, ctx.getSource(), null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> clearChat(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"))));
        registerAliases(dispatcher, clearChat, "clearchat");
    }

    // -- /top, /bottom, /jump, /tppos -----------------------------------------------------------

    private static <S, P> void registerTeleports(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                 TeleportRequests teleports) {
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:top").requires(platform.gamemasterRequirement())
                .executes(ctx -> vertical(platform, teleports, ctx.getSource(), true)), "top");
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:bottom").requires(platform.gamemasterRequirement())
                .executes(ctx -> vertical(platform, teleports, ctx.getSource(), false)), "bottom");
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:jump").requires(platform.gamemasterRequirement())
                .executes(ctx -> jump(platform, teleports, ctx.getSource(), "teleport.position-success")), "jump", "j", "jumpto");
        // Bukkit's /there also sends selected entities; here it is /jump for yourself.
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:there").requires(platform.gamemasterRequirement())
                .executes(ctx -> jump(platform, teleports, ctx.getSource(), "teleport.there-success")), "there", "tpthere");

        // One greedy argument: Brigadier's word arguments cannot hold the "~" of relative coordinates.
        LiteralArgumentBuilder<S> tppos = LiteralArgumentBuilder.<S>literal("allium:tppos")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("position", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining();
                            int words = typed.trim().isEmpty() ? 0 : typed.trim().split("\\s+").length;
                            if (words == 5 && typed.endsWith(" ") || words == 6 && !typed.endsWith(" ")) {
                                String head = typed.endsWith(" ") ? typed : typed.substring(0, typed.lastIndexOf(' ') + 1);
                                String part = typed.substring(head.length()).toLowerCase(Locale.ROOT);
                                for (String id : platform.worldIds(ctx.getSource())) {
                                    String label = NativeRtp.label(id);
                                    if (label.startsWith(part)) builder.suggest(head + label);
                                }
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> tppos(platform, teleports, ctx.getSource(),
                                StringArgumentType.getString(ctx, "position"))));
        registerAliases(dispatcher, tppos, "tppos");
    }

    private static <S, P> int vertical(NativePlatform<S, P> platform, TeleportRequests teleports, S source, boolean up) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        NativeConfig cfg = platform.config(source);
        Homes.Position at = platform.positionOf(player);
        NativeRtp.World world = platform.world(source, at.world);
        if (world == null) return unsupported(platform, source);
        int x = (int) Math.floor(at.x);
        int z = (int) Math.floor(at.z);
        int feet = (int) Math.floor(at.y);
        int y = Integer.MIN_VALUE;
        if (up) {
            int top = world.topY(x, z);
            for (int at2 = Math.min(top + 1, world.maxY() - 1); at2 > feet && y == Integer.MIN_VALUE; at2--) {
                if (NativeRtp.safeSpot(world, x, at2, z)) y = at2;
            }
            // Over the sea the highest block is water: float on it, as Essentials' /top does.
            if (y == Integer.MIN_VALUE && top + 1 > feet && top + 2 <= world.maxY()
                    && "minecraft:water".equals(world.blockId(x, top, z))
                    && world.open(x, top + 1, z) && world.open(x, top + 2, z)) {
                y = top + 1;
            }
        } else {
            for (int at2 = world.minY() + 1; at2 < feet && y == Integer.MIN_VALUE; at2++) {
                if (NativeRtp.safeSpot(world, x, at2, z)) y = at2;
            }
        }
        if (y == Integer.MIN_VALUE) {
            platform.tell(player, up
                    ? cfg.message("teleport.top-none", "{prefix} &cThere is no safe place to stand above you.")
                    : cfg.message("teleport.bottom-none", "{prefix} &cThere is no safe place to stand below you."));
            return 0;
        }
        return move(platform, teleports, source, player, new Homes.Position(at.world, x + 0.5, y, z + 0.5, at.yaw, at.pitch));
    }

    /** {@code /jump} and {@code /there}; {@code successKey} is the lang key that reports where the player landed. */
    private static <S, P> int jump(NativePlatform<S, P> platform, TeleportRequests teleports, S source, String successKey) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        Homes.Position at = platform.positionOf(player);
        NativeRtp.World world = platform.world(source, at.world);
        if (world == null) return unsupported(platform, source);
        int[] target = platform.targetBlock(player, JUMP_REACH);
        int y = Integer.MIN_VALUE;
        if (target != null) {
            for (int at2 = target[1] + 1; at2 <= Math.min(world.maxY() - 1, target[1] + 64) && y == Integer.MIN_VALUE; at2++) {
                if (world.open(target[0], at2, target[2]) && world.open(target[0], at2 + 1, target[2])) y = at2;
            }
        }
        if (y == Integer.MIN_VALUE) {
            platform.tell(player, platform.config(source).message("teleport.jump-none",
                    "{prefix} &cNo block in sight to jump to."));
            return 0;
        }
        return move(platform, teleports, source, player,
                new Homes.Position(at.world, target[0] + 0.5, y, target[2] + 0.5, at.yaw, at.pitch), successKey);
    }

    /** {@code /tppos <x> <y> <z> [yaw] [pitch] [world]}. */
    private static <S, P> int tppos(NativePlatform<S, P> platform, TeleportRequests teleports, S source, String raw) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        String[] parts = raw.trim().split("\\s+");
        if (parts.length != 3 && parts.length != 5 && parts.length != 6) {
            NativeMessages.say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/tppos <x> <y> <z> [yaw] [pitch] [world]");
            return 0;
        }
        Homes.Position at = platform.positionOf(player);
        String worldId = at.world;
        if (parts.length == 6) {
            worldId = NativeRtp.matchWorld(parts[5], platform.worldIds(source));
            if (worldId == null) {
                platform.reply(source, platform.config(source).format("rtp.unknown-location",
                        "{prefix} &cNo random teleport location or world named &f{location}&c.", "{location}", parts[5]));
                return 0;
            }
        }
        try {
            double x = coordinate(parts[0], at.x, true);
            double y = coordinate(parts[1], at.y, false);
            double z = coordinate(parts[2], at.z, true);
            float yaw = parts.length >= 5 ? (float) coordinate(parts[3], at.yaw, false) : at.yaw;
            float pitch = parts.length >= 5 ? (float) coordinate(parts[4], at.pitch, false) : at.pitch;
            if (Math.abs(x) > 29999984 || Math.abs(z) > 29999984 || Math.abs(y) > 20000000 || pitch < -90 || pitch > 90) {
                throw new NumberFormatException();
            }
            return move(platform, teleports, source, player, new Homes.Position(worldId, x, y, z, yaw, pitch));
        } catch (NumberFormatException invalid) {
            NativeMessages.say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/tppos <x> <y> <z> [yaw] [pitch] [world]");
            return 0;
        }
    }

    /** {@code 12}, {@code -3.5}, {@code ~} or {@code ~4}; whole x and z land in the middle of the block. */
    static double coordinate(String raw, double current, boolean centre) {
        String text = raw.trim();
        if (text.startsWith("~")) {
            String rest = text.substring(1);
            return current + (rest.isEmpty() ? 0 : finite(Double.parseDouble(rest)));
        }
        double value = finite(Double.parseDouble(text));
        return centre && text.indexOf('.') < 0 ? value + 0.5 : value;
    }

    private static double finite(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) throw new NumberFormatException();
        return value;
    }

    private static <S, P> int move(NativePlatform<S, P> platform, TeleportRequests teleports, S source, P player,
                                   Homes.Position destination) {
        return move(platform, teleports, source, player, destination, "teleport.position-success");
    }

    private static <S, P> int move(NativePlatform<S, P> platform, TeleportRequests teleports, S source, P player,
                                   Homes.Position destination, String successKey) {
        Homes.Position previous = platform.positionOf(player);
        if (!platform.teleport(source, player, destination)) {
            NativeMessages.say(platform, source, "teleport.failed", "{prefix} &cThe teleport could not be completed.");
            return 0;
        }
        if (teleports != null) teleports.recordBack(platform.id(player), previous);
        platform.tell(player, platform.config(source).message(successKey,
                "{prefix} &aTeleported to &f{x}, {y}, {z}&a in &f{world}&a.",
                "{x}", one(destination.x), "{y}", one(destination.y), "{z}", one(destination.z),
                "{world}", NativeRtp.label(destination.world)));
        return 1;
    }

    // -- /god, /speed, /ext, /burn, /nv ---------------------------------------------------------

    private interface Toggle<S, P> {
        int apply(S source, P target, boolean self, String state);
    }

    private static <S, P> void registerPlayerToggles(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                     SuggestionProvider<S> onlinePlayers) {
        registerTargeted(dispatcher, platform, onlinePlayers, "god", (source, target, self, state) -> {
            Boolean current = platform.god(target);
            if (current == null || !platform.setGod(target, !current)) return unsupported(platform, source);
            String shown = !current ? "\u00a7aenabled" : "\u00a7cdisabled";
            NativeConfig cfg = platform.config(source);
            NativeConfig.Message message = cfg.message("player.god-toggle", "{prefix} &fGod mode {state} &ffor &d{player}&f.",
                    "{state}", shown, "{player}", platform.name(target));
            reply(platform, source, message);
            if (!self) platform.tell(target, message);
            return 1;
        }, false, "god");

        registerTargeted(dispatcher, platform, onlinePlayers, "ext", (source, target, self, state) -> {
            if (!platform.extinguish(target)) return unsupported(platform, source);
            NativeConfig cfg = platform.config(source);
            NativeConfig.Message toTarget = cfg.message("utility.ext-self", "{prefix} &aYou have been extinguished.");
            if (self) {
                reply(platform, source, toTarget);
            } else {
                reply(platform, source, cfg.message("utility.ext-other", "{prefix} &aExtinguished &f{player}&a.",
                        "{player}", platform.name(target)));
                platform.tell(target, toTarget);
            }
            return 1;
        }, false, "ext", "extinguish");

        registerTargeted(dispatcher, platform, onlinePlayers, "nv", (source, target, self, state) -> {
            Boolean current = platform.nightVision(target);
            if (current == null) return unsupported(platform, source);
            boolean next = state == null ? !current : "on".equalsIgnoreCase(state);
            if (state != null && !"on".equalsIgnoreCase(state) && !"off".equalsIgnoreCase(state)) {
                NativeMessages.say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/nv [on|off] [player]");
                return 0;
            }
            if (!platform.setNightVision(target, next)) return unsupported(platform, source);
            NativeConfig.Message message = platform.config(source).message("utility.nv-toggle",
                    "{prefix} &fNight vision {state} &ffor &d{player}&f.",
                    "{state}", next ? "\u00a7aenabled" : "\u00a7cdisabled", "{player}", platform.name(target));
            reply(platform, source, message);
            if (!self) platform.tell(target, message);
            return 1;
        }, true, "nv", "nightvision");

        LiteralArgumentBuilder<S> burn = LiteralArgumentBuilder.<S>literal("allium:burn")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> burn(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"), 10, false))
                        .then(NativeMessages.silentFlag(platform, ctx -> burn(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), 10, true)))
                        .then(RequiredArgumentBuilder.<S, Integer>argument("seconds", IntegerArgumentType.integer())
                                .executes(ctx -> burn(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"),
                                        IntegerArgumentType.getInteger(ctx, "seconds"), false))
                                .then(NativeMessages.silentFlag(platform, ctx -> burn(platform, ctx.getSource(),
                                        StringArgumentType.getString(ctx, "player"),
                                        IntegerArgumentType.getInteger(ctx, "seconds"), true)))));
        registerAliases(dispatcher, burn, "burn");

        registerSpeed(dispatcher, platform, onlinePlayers, "speed", null, "speed");
        registerSpeed(dispatcher, platform, onlinePlayers, "walkspeed", Boolean.FALSE, "walkspeed", "wspeed");
        registerSpeed(dispatcher, platform, onlinePlayers, "flyspeed", Boolean.TRUE, "flyspeed", "fspeed");
    }

    /** {@code /<name> [state] [player]} or {@code /<name> [player]}: the player is the sender unless named. */
    private static <S, P> void registerTargeted(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                                SuggestionProvider<S> onlinePlayers, String name, Toggle<S, P> action,
                                                boolean withState, String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    P self = requirePlayer(platform, ctx.getSource());
                    return self == null ? 0 : action.apply(ctx.getSource(), self, true, null);
                });
        RequiredArgumentBuilder<S, String> player = RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                .suggests(onlinePlayers)
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P target = resolve(platform, source, StringArgumentType.getString(ctx, "player"));
                    return target == null ? 0 : action.apply(source, target, isSelf(platform, source, target), null);
                });
        if (withState) {
            for (String state : new String[]{"on", "off"}) {
                root.then(LiteralArgumentBuilder.<S>literal(state)
                        .executes(ctx -> {
                            P self = requirePlayer(platform, ctx.getSource());
                            return self == null ? 0 : action.apply(ctx.getSource(), self, true, state);
                        })
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> {
                                    S source = ctx.getSource();
                                    P target = resolve(platform, source, StringArgumentType.getString(ctx, "player"));
                                    return target == null ? 0 : action.apply(source, target, isSelf(platform, source, target), state);
                                })));
            }
            root.then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                    .suggests(onlinePlayers)
                    .executes(ctx -> {
                        S source = ctx.getSource();
                        P target = resolve(platform, source, StringArgumentType.getString(ctx, "player"));
                        return target == null ? 0 : action.apply(source, target, isSelf(platform, source, target), null);
                    }));
        } else {
            root.then(player);
        }
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> int burn(NativePlatform<S, P> platform, S source, String name, int seconds, boolean silent) {
        NativeConfig cfg = platform.config(source);
        if (seconds < 1 || seconds > 300) {
            reply(platform, source, cfg.message("utility.burn-invalid", "{prefix} &cBurn duration must be between 1 and 300 seconds."));
            return 0;
        }
        P target = resolve(platform, source, name);
        if (target == null) return 0;
        if (!platform.ignite(target, seconds)) return unsupported(platform, source);
        reply(platform, source, cfg.message("utility.burn", "{prefix} &cSet &f{player} &con fire for &f{seconds}s&c.",
                "{player}", platform.name(target), "{seconds}", Integer.toString(seconds)));
        P actor = platform.playerOrNull(source);
        if (actor == null || !platform.id(actor).equals(platform.id(target))) {
            NativeMessages.notifyTarget(platform, source, target, false, silent, "utility.burn-notice",
                    "{prefix} &cYou were set on fire for &f{seconds}s&c.",
                    "{prefix} &f{staff} &cset you on fire for &f{seconds}s&c.",
                    "{seconds}", Integer.toString(seconds));
        }
        return 1;
    }

    private static <S, P> void registerSpeed(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             SuggestionProvider<S> onlinePlayers, String name, Boolean fixedFly,
                                             String... labels) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.gamemasterRequirement())
                .then(speedValue(platform, onlinePlayers, fixedFly));
        if (fixedFly == null) {
            root.then(LiteralArgumentBuilder.<S>literal("walk").then(speedValue(platform, onlinePlayers, Boolean.FALSE)));
            root.then(LiteralArgumentBuilder.<S>literal("fly").then(speedValue(platform, onlinePlayers, Boolean.TRUE)));
        }
        registerAliases(dispatcher, root, labels);
    }

    private static <S, P> RequiredArgumentBuilder<S, String> speedValue(NativePlatform<S, P> platform,
                                                                        SuggestionProvider<S> onlinePlayers, Boolean fly) {
        return RequiredArgumentBuilder.<S, String>argument("speed", StringArgumentType.word())
                .suggests((ctx, builder) -> {
                    for (String value : new String[]{"1", "2", "5", "10", "reset"}) {
                        if (value.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(value);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> {
                    P self = requirePlayer(platform, ctx.getSource());
                    return self == null ? 0 : speed(platform, ctx.getSource(), self, fly, StringArgumentType.getString(ctx, "speed"));
                })
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> {
                            P target = resolve(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"));
                            return target == null ? 0 : speed(platform, ctx.getSource(), target, fly,
                                    StringArgumentType.getString(ctx, "speed"));
                        }));
    }

    private static <S, P> int speed(NativePlatform<S, P> platform, S source, P target, Boolean fixedFly, String raw) {
        Float display = parseSpeed(raw);
        if (display == null) {
            NativeMessages.say(platform, source, "player.speed-invalid", "{prefix} &cSpeed must be 0 to 10, or reset.");
            return 0;
        }
        boolean fly = fixedFly != null ? fixedFly : platform.isFlying(target);
        if (!platform.setAbilitySpeed(target, fly, abilitySpeed(fly, display))) return unsupported(platform, source);
        NativeConfig cfg = platform.config(source);
        String type = fly ? "Fly" : "Walk";
        String shown = formatSpeed(display);
        NativeConfig.Message own = cfg.message("player.speed-set", "{prefix} &a{type} speed set to &f{speed}&a.",
                "{type}", type, "{speed}", shown);
        if (isSelf(platform, source, target)) {
            reply(platform, source, own);
        } else {
            reply(platform, source, cfg.message("player.speed-set-other",
                    "{prefix} &aSet &f{player}&a's &f{type} &aspeed to &f{speed}&a.",
                    "{player}", platform.name(target), "{type}", type, "{speed}", shown));
            platform.tell(target, own);
        }
        return 1;
    }

    /** {@code 0}..{@code 10} or {@code reset} (1); null for anything else. */
    static Float parseSpeed(String raw) {
        if ("reset".equalsIgnoreCase(raw)) return 1F;
        try {
            float value = Float.parseFloat(raw.trim());
            return Float.isNaN(value) || value < 0F || value > 10F ? null : value;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /**
     * The vanilla ability value for display speed {@code 0..10}: 1 is vanilla (walk 0.1, fly 0.05), 10 is
     * 0.5, as Bukkit's {@code setWalkSpeed}/{@code setFlySpeed} (which store half their value) do.
     */
    static float abilitySpeed(boolean fly, float display) {
        float vanilla = fly ? 0.1F : 0.2F;
        float clamped = Math.max(0F, Math.min(10F, display));
        float bukkit = clamped < 1F ? vanilla * clamped : (clamped - 1F) / 9F * (1F - vanilla) + vanilla;
        return Math.max(0F, Math.min(1F, bukkit)) / 2F;
    }

    static String formatSpeed(float value) {
        if (Math.abs(value - Math.rint(value)) < 1e-5) return Long.toString(Math.round(value));
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    // -- /hat, /repair -------------------------------------------------------------------------

    private static <S, P> void registerItems(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:hat").requires(platform.gamemasterRequirement())
                .executes(ctx -> {
                    S source = ctx.getSource();
                    P player = requirePlayer(platform, source);
                    if (player == null) return 0;
                    String worn = platform.wearHeldItem(player);
                    if (worn == null) return unsupported(platform, source);
                    NativeConfig cfg = platform.config(source);
                    if (worn.isEmpty()) {
                        platform.tell(player, cfg.message("utility.hold-item", "{prefix} &cHold an item in your main hand."));
                        return 0;
                    }
                    platform.tell(player, cfg.message("utility.hat-equipped", "{prefix} &aEquipped &f{item} &aas your hat.",
                            "{item}", itemName(worn)));
                    return 1;
                }), "hat");

        LiteralArgumentBuilder<S> repair = LiteralArgumentBuilder.<S>literal("allium:repair")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> repair(platform, ctx.getSource(), false))
                .then(LiteralArgumentBuilder.<S>literal("hand").executes(ctx -> repair(platform, ctx.getSource(), false)))
                .then(LiteralArgumentBuilder.<S>literal("all").executes(ctx -> repair(platform, ctx.getSource(), true)));
        registerAliases(dispatcher, repair, "repair", "fix");
    }

    private static <S, P> int repair(NativePlatform<S, P> platform, S source, boolean all) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        List<String> repaired = platform.repair(player, all);
        if (repaired == null) return unsupported(platform, source);
        NativeConfig cfg = platform.config(source);
        if (repaired.isEmpty()) {
            platform.tell(player, all
                    ? cfg.message("utility.repair-none", "{prefix} &7No damaged items found to repair.")
                    : cfg.message("utility.repair-hold-damaged", "{prefix} &cHold a damaged item to repair."));
            return 0;
        }
        List<String> names = new ArrayList<String>();
        for (String id : repaired) names.add(itemName(id));
        platform.tell(player, cfg.message(all ? "utility.repair-all" : "utility.repair-held", "{prefix} &aRepaired &f{items}&a.",
                "{count}", Integer.toString(repaired.size()), "{items}", String.join(", ", names)));
        return 1;
    }

    /** {@code minecraft:diamond_sword} as {@code Diamond Sword}. */
    static String itemName(String id) {
        String path = id.indexOf(':') >= 0 ? id.substring(id.indexOf(':') + 1) : id;
        StringBuilder out = new StringBuilder();
        for (String word : path.split("_")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }

    // -- Menus ----------------------------------------------------------------------------------

    private static <S, P> void registerMenus(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                             SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> enderChest = LiteralArgumentBuilder.<S>literal("allium:enderchest")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> menu(platform, ctx.getSource(), "enderchest", null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> menu(platform, ctx.getSource(), "enderchest", StringArgumentType.getString(ctx, "player"))));
        registerAliases(dispatcher, enderChest, "enderchest", "echest", "ec");
        registerMenu(dispatcher, platform, "workbench", "workbench", "workbench", "craft", "wb", "wbench");
        LiteralArgumentBuilder<S> anvil = LiteralArgumentBuilder.<S>literal("allium:anvil")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> menu(platform, ctx.getSource(), "anvil", null))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, "allium.anvil.others")))
                        .suggests(onlinePlayers)
                        .executes(ctx -> anvilFor(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"), false))
                        .then(NativeMessages.silentFlag(platform, ctx -> anvilFor(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), true))));
        registerAliases(dispatcher, anvil, "anvil");
        registerMenu(dispatcher, platform, "grindstone", "grindstone", "grindstone");
        registerMenu(dispatcher, platform, "stonecutter", "stonecutter", "stonecutter");
        registerMenu(dispatcher, platform, "loom", "loom", "loom");
        registerMenu(dispatcher, platform, "smithing", "smithing", "smithing", "smithingtable");
        registerMenu(dispatcher, platform, "cartographytable", "cartography", "cartographytable", "carttable");
        registerMenu(dispatcher, platform, "disposal", "disposal", "disposal", "trash", "dispose");
    }

    private static <S, P> int anvilFor(NativePlatform<S, P> platform, S source, String name, boolean silent) {
        P target = resolve(platform, source, name);
        if (target == null) return 0;
        if (!platform.openMenu(target, "anvil", target)) return unsupported(platform, source);
        P actor = platform.playerOrNull(source);
        if (actor == null || !platform.id(actor).equals(platform.id(target))) {
            if (!silent) NativeMessages.say(platform, source, "utility.anvil-opened",
                    "{prefix} &aOpened an anvil for &f{player}&a.", "{player}", platform.name(target));
            NativeMessages.notifyTarget(platform, source, target, false, silent, "utility.anvil-notice",
                    "{prefix} &aAn anvil was opened for you.", "{prefix} &f{staff} &aopened an anvil for you.");
        }
        return 1;
    }

    private static <S, P> void registerMenu(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                            String name, String kind, String... labels) {
        registerAliases(dispatcher, LiteralArgumentBuilder.<S>literal("allium:" + name).requires(platform.gamemasterRequirement())
                .executes(ctx -> menu(platform, ctx.getSource(), kind, null)), labels);
    }

    private static <S, P> int menu(NativePlatform<S, P> platform, S source, String kind, String ownerName) {
        P viewer = requirePlayer(platform, source);
        if (viewer == null) return 0;
        P owner = viewer;
        if (ownerName != null) {
            owner = resolve(platform, source, ownerName);
            if (owner == null) return 0;
        }
        return platform.openMenu(viewer, kind, owner) ? 1 : unsupported(platform, source);
    }

    // -- /clearchat -----------------------------------------------------------------------------

    private static <S, P> int clearChat(NativePlatform<S, P> platform, S source, String name) {
        Collection<P> targets;
        if (name == null) {
            targets = platform.onlinePlayers(source);
        } else {
            P target = resolve(platform, source, name);
            if (target == null) return 0;
            targets = java.util.Collections.singletonList(target);
        }
        StringBuilder blank = new StringBuilder();
        for (int i = 0; i < CLEAR_LINES; i++) blank.append(i == 0 ? " " : "\n ");
        for (P target : targets) platform.send(target, blank.toString());
        reply(platform, source, platform.config(source).message("chat.clear.success", "{prefix} &aChat cleared."));
        return 1;
    }

    // -- Helpers --------------------------------------------------------------------------------

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        platform.reply(source, platform.config(source).format("error.unsupported-version",
                "{prefix} &cThat is not available on this server's Minecraft version."));
        return 0;
    }

    private static <S, P> void reply(NativePlatform<S, P> platform, S source, NativeConfig.Message message) {
        P player = platform.playerOrNull(source);
        if (player != null) platform.tell(player, message);
        else if (message.text != null && !message.text.isEmpty()) platform.reply(source, message.text);
    }

    private static <S, P> boolean isSelf(NativePlatform<S, P> platform, S source, P target) {
        P self = platform.playerOrNull(source);
        return self != null && platform.id(self).equals(platform.id(target));
    }

    private static String one(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static <S, P> P requirePlayer(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        if (player == null) {
            platform.reply(source, platform.config(source)
                    .format("error.player-only", "{prefix} &cThis command can only be used by players."));
        }
        return player;
    }

    private static <S, P> P resolve(NativePlatform<S, P> platform, S source, String query) {
        Collection<P> online = platform.onlinePlayers(source);
        for (P player : online) {
            if (query.equalsIgnoreCase(platform.name(player))) return player;
        }
        List<P> ranked = PlayerNameSearch.rankedMatches(online, query, p -> true, platform::id, platform::name,
                platform::name);
        if (ranked.isEmpty()) {
            NativeMessages.say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", query);
            return null;
        }
        return ranked.get(0);
    }

    private static <S> void registerAliases(CommandDispatcher<S> dispatcher, LiteralArgumentBuilder<S> root,
                                            String... labels) {
        NativeCommandTree.register(dispatcher, root, labels);
    }
}
