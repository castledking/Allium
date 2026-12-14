package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.SilentActions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.notifyTarget;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * The fun commands on native Fabric and NeoForge: {@code /smite}, {@code /explode}, {@code /antioch},
 * {@code /nuke}, {@code /fireball} and {@code /skull}, for operators (permission level 2) as their
 * Bukkit permissions default to op. Native servers have no crater regeneration, so the explosions of
 * {@code /explode}, {@code /antioch} and {@code /nuke} hurt and knock back but break no blocks.
 */
public final class NativeFunCommands {
    /** How far {@code /smite} and {@code /antioch} look for a block, as on Bukkit. */
    static final int REACH = 128;
    /** {@code /explode}'s powers, as explosions.yml's defaults on Bukkit. */
    static final int MIN_POWER = 1;
    static final int MAX_POWER = 10;
    static final int DEFAULT_POWER = 2;
    /** {@code /fireball}'s default and fastest speeds, as on Bukkit. */
    static final double DEFAULT_SPEED = 2.0D;
    static final double MAX_SPEED = 8.0D;
    /** Primed TNT's fuse, as vanilla's. */
    static final int TNT_FUSE = 80;
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");

    /** {@code /fireball} types and their entity ids; a list means "the first this game knows". */
    static final Map<String, String[]> PROJECTILES = new LinkedHashMap<String, String[]>();

    static {
        PROJECTILES.put("fireball", new String[]{"minecraft:fireball"});
        PROJECTILES.put("small", new String[]{"minecraft:small_fireball"});
        PROJECTILES.put("large", new String[]{"minecraft:fireball"});
        PROJECTILES.put("arrow", new String[]{"minecraft:arrow"});
        PROJECTILES.put("skull", new String[]{"minecraft:wither_skull"});
        PROJECTILES.put("egg", new String[]{"minecraft:egg"});
        PROJECTILES.put("snowball", new String[]{"minecraft:snowball"});
        PROJECTILES.put("expbottle", new String[]{"minecraft:experience_bottle"});
        PROJECTILES.put("dragon", new String[]{"minecraft:dragon_fireball"});
        PROJECTILES.put("splashpotion", new String[]{"minecraft:splash_potion", "minecraft:potion"});
        PROJECTILES.put("lingeringpotion", new String[]{"minecraft:lingering_potion", "minecraft:potion"});
        PROJECTILES.put("trident", new String[]{"minecraft:trident"});
        PROJECTILES.put("windcharge", new String[]{"minecraft:wind_charge"});
    }

    private NativeFunCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> smite = LiteralArgumentBuilder.<S>literal("allium:smite")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> smite(platform, ctx.getSource(), null, false))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> smite(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"), false))
                        .then(LiteralArgumentBuilder.<S>literal(SilentActions.FLAG)
                                .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, SilentActions.PERMISSION)))
                                .executes(ctx -> smite(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"), true))));
        NativeCommandTree.register(dispatcher, smite, "smite", "lightning", "strike", "shock", "thor");

        LiteralArgumentBuilder<S> explode = LiteralArgumentBuilder.<S>literal("allium:explode")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> explode(platform, ctx.getSource(), new String[0]))
                .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> explode(platform, ctx.getSource(),
                                new String[]{StringArgumentType.getString(ctx, "target")}))
                        .then(RequiredArgumentBuilder.<S, String>argument("power", StringArgumentType.word())
                                .executes(ctx -> explode(platform, ctx.getSource(), new String[]{
                                        StringArgumentType.getString(ctx, "target"), StringArgumentType.getString(ctx, "power")}))));
        NativeCommandTree.register(dispatcher, explode, "explode");

        LiteralArgumentBuilder<S> antioch = LiteralArgumentBuilder.<S>literal("allium:antioch")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> antioch(platform, ctx.getSource()));
        NativeCommandTree.register(dispatcher, antioch, "antioch", "grenade", "tnt");

        LiteralArgumentBuilder<S> nuke = LiteralArgumentBuilder.<S>literal("allium:nuke")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> nuke(platform, ctx.getSource(), ""))
                .then(RequiredArgumentBuilder.<S, String>argument("players", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> onlinePlayers.getSuggestions(ctx,
                                builder.createOffset(builder.getStart() + builder.getRemaining().lastIndexOf(' ') + 1)))
                        .executes(ctx -> nuke(platform, ctx.getSource(), StringArgumentType.getString(ctx, "players"))));
        NativeCommandTree.register(dispatcher, nuke, "nuke");

        SuggestionProvider<S> types = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String type : PROJECTILES.keySet()) if (type.startsWith(typed)) builder.suggest(type);
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> fireball = LiteralArgumentBuilder.<S>literal("allium:fireball")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> fireball(platform, ctx.getSource(), new String[0]))
                .then(RequiredArgumentBuilder.<S, String>argument("args", StringArgumentType.greedyString())
                        .suggests(types)
                        .executes(ctx -> fireball(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "args").trim().split("\\s+"))));
        NativeCommandTree.register(dispatcher, fireball, "fireball", "fireentity", "fireskull");

        LiteralArgumentBuilder<S> skull = LiteralArgumentBuilder.<S>literal("allium:skull")
                .requires(platform.operatorPermission("allium.skull"))
                .executes(ctx -> skull(platform, ctx.getSource(), null, null))
                .then(RequiredArgumentBuilder.<S, String>argument("owner", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> skull(platform, ctx.getSource(), StringArgumentType.getString(ctx, "owner"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> skull(platform, ctx.getSource(), StringArgumentType.getString(ctx, "owner"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, skull, "skull", "head", "playerhead", "playerskull");
    }

    // -- /smite -----------------------------------------------------------------------------------

    private static <S, P> int smite(NativePlatform<S, P> platform, S source, String name, boolean silent) {
        if (name != null) {
            P target = resolvePlayer(platform, source, name);
            if (target == null) return 0;
            Homes.Position at = platform.positionOf(target);
            if (!platform.lightning(source, at.world, at.x, at.y, at.z)) return unsupported(platform, source);
            notifyTarget(platform, source, target, platform.id(target).equals(senderId(platform, source)), silent,
                    "utility.smited", "{prefix} &cYou were struck by lightning.",
                    "{prefix} &cYou were struck by lightning from &f{staff}&c.");
            if (!platform.id(target).equals(senderId(platform, source))) {
                say(platform, source, "utility.smite", "{prefix} &eStruck &f{player} &ewith lightning.",
                        "{player}", platform.name(target));
            }
            return 1;
        }
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        int[] block = platform.targetBlock(player, REACH);
        if (block == null) {
            say(platform, source, "utility.smite-no-target", "{prefix} &cNo block in sight to smite.");
            return 0;
        }
        Homes.Position at = platform.positionOf(player);
        if (!platform.lightning(source, at.world, block[0] + 0.5D, block[1] + 1.0D, block[2] + 0.5D)) {
            return unsupported(platform, source);
        }
        say(platform, source, "utility.smite-here", "{prefix} &eStruck lightning at &f{x}, {y}, {z}&e.",
                "{x}", Integer.toString(block[0]), "{y}", Integer.toString(block[1] + 1), "{z}", Integer.toString(block[2]));
        return 1;
    }

    // -- /explode [player] [power] ----------------------------------------------------------------

    private static <S, P> int explode(NativePlatform<S, P> platform, S source, String[] args) {
        String targetName = null;
        String rawPower = null;
        if (args.length == 1) {
            if (args[0].matches("-?[0-9]+")) rawPower = args[0];
            else targetName = args[0];
        } else if (args.length == 2) {
            targetName = args[0];
            rawPower = args[1];
        }
        Integer power = power(rawPower);
        if (power == null) {
            say(platform, source, "explosion.explode.invalid-power",
                    "{prefix} &cPower must be a whole number from &f{min} &cto &f{max}&c.",
                    "{min}", Integer.toString(MIN_POWER), "{max}", Integer.toString(MAX_POWER));
            return 0;
        }
        P target = targetName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        Homes.Position at = platform.positionOf(target);
        if (!platform.explode(source, at.world, at.x, at.y + 1.0D, at.z, power)) return unsupported(platform, source);
        if (platform.id(target).equals(senderId(platform, source))) {
            say(platform, source, "explosion.explode.self", "{prefix} &aExploding with power &e{power}&a.",
                    "{power}", Integer.toString(power));
        } else {
            say(platform, source, "explosion.explode.other", "{prefix} &aExploding &e{player} &awith power &e{power}&a.",
                    "{player}", platform.name(target), "{power}", Integer.toString(power));
        }
        return 1;
    }

    /** The power, or null when it is not a whole number from {@link #MIN_POWER} to {@link #MAX_POWER}. */
    static Integer power(String raw) {
        if (raw == null) return DEFAULT_POWER;
        try {
            int power = Integer.parseInt(raw);
            return power < MIN_POWER || power > MAX_POWER ? null : power;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    // -- /antioch ---------------------------------------------------------------------------------

    private static <S, P> int antioch(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        double[] spot = platform.targetFace(player, REACH);
        if (spot == null) {
            say(platform, source, "explosion.no-target", "{prefix} &cNo block in sight.");
            return 0;
        }
        Homes.Position at = platform.positionOf(player);
        if (!platform.primeTnt(source, at.world, spot[0], spot[1], spot[2], TNT_FUSE, player)) {
            return unsupported(platform, source);
        }
        String announcement = platform.config(source).format("explosion.antioch",
                "&f...lobbest thou thy Holy Hand Grenade of Antioch towards thy foe,\n&fwho being naughty in My sight, shall snuff it.",
                "{player}", platform.name(player));
        if (announcement != null && !announcement.isEmpty()) platform.broadcast(source, announcement);
        return 1;
    }

    // -- /nuke [players...] -----------------------------------------------------------------------

    private static <S, P> int nuke(NativePlatform<S, P> platform, S source, String names) {
        Set<P> targets = new LinkedHashSet<P>();
        String trimmed = names.trim();
        if (trimmed.isEmpty()) {
            targets.addAll(platform.onlinePlayers(source));
        } else {
            for (String name : trimmed.split("\\s+")) {
                P target = resolvePlayer(platform, source, name);
                if (target == null) return 0;
                targets.add(target);
            }
        }
        List<String> nuked = new ArrayList<String>();
        for (P target : targets) {
            if (!drop(platform, source, target)) return nuked.isEmpty() ? unsupported(platform, source) : 1;
            nuked.add(platform.name(target));
            tell(platform, source, target, "explosion.nuke.incoming", "{prefix} &5May death rain upon them.");
        }
        UUID self = senderId(platform, source);
        boolean onlySelf = targets.size() == 1 && self != null && platform.id(targets.iterator().next()).equals(self);
        if (!onlySelf && !nuked.isEmpty()) {
            say(platform, source, "explosion.nuke.sent", "{prefix} &5Nuked &f{players}&5.",
                    "{players}", String.join(", ", nuked));
        }
        return nuked.size();
    }

    /** Essentials' pattern: a 5 by 5 grid of TNT, five blocks apart, 64 blocks above the highest block. */
    private static <S, P> boolean drop(NativePlatform<S, P> platform, S source, P target) {
        Homes.Position at = platform.positionOf(target);
        int baseX = (int) Math.floor(at.x);
        int baseZ = (int) Math.floor(at.z);
        Integer surface = platform.surfaceY(source, at.world, baseX, baseZ);
        double y = (surface == null ? Math.floor(at.y) : surface) + 64;
        for (int x = -10; x <= 10; x += 5) {
            for (int z = -10; z <= 10; z += 5) {
                if (!platform.primeTnt(source, at.world, baseX + x + 0.5D, y, baseZ + z + 0.5D, TNT_FUSE, null)) return false;
            }
        }
        return true;
    }

    // -- /fireball [type] [speed] [ride] ----------------------------------------------------------

    private static <S, P> int fireball(NativePlatform<S, P> platform, S source, String[] args) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        List<String> words = new ArrayList<String>();
        for (String arg : args) if (!arg.isEmpty()) words.add(arg);
        boolean ride = !words.isEmpty() && words.get(words.size() - 1).equalsIgnoreCase("ride");
        if (ride) words.remove(words.size() - 1);
        String type = "fireball";
        if (!words.isEmpty() && !isNumber(words.get(0))) type = words.remove(0).toLowerCase(Locale.ROOT);
        double speed = DEFAULT_SPEED;
        if (!words.isEmpty()) {
            Double parsed = isNumber(words.get(0)) ? Double.valueOf(words.remove(0)) : null;
            if (parsed == null || parsed < 0 || parsed > MAX_SPEED || !words.isEmpty()) {
                say(platform, source, "explosion.fireball.invalid-speed", "{prefix} &cSpeed must be a number from &f0 &cto &f{max}&c.",
                        "{max}", one(MAX_SPEED));
                return 0;
            }
            speed = parsed;
        }
        String[] ids = PROJECTILES.get(type);
        if (ids == null) {
            say(platform, source, "explosion.fireball.unknown-type", "{prefix} &cUnknown projectile &f{type}&c. Projectiles: &f{types}",
                    "{type}", type, "{types}", String.join(", ", PROJECTILES.keySet()));
            return 0;
        }
        Homes.Position at = platform.positionOf(player);
        double[] look = direction(at.yaw, at.pitch);
        double x = at.x + look[0] * 1.5D;
        double y = at.y + 1.62D + look[1] * 1.5D;
        double z = at.z + look[2] * 1.5D;
        String tag = "allium_fireball_" + Long.toHexString(System.nanoTime());
        String nbt = projectileNbt(look, speed, platform.id(player), tag);
        IllegalArgumentException last = null;
        for (String id : ids) {
            try {
                Integer summoned = platform.runAt(source, at.world, x, y, z,
                        "summon " + id + " " + coordinate(x) + " " + coordinate(y) + " " + coordinate(z) + " " + nbt);
                if (summoned == null) return unsupported(platform, source);
                last = null;
                break;
            } catch (IllegalArgumentException refused) {
                last = refused;
            }
        }
        if (last != null) {
            say(platform, source, "explosion.fireball.unknown-type", "{prefix} &cUnknown projectile &f{type}&c. Projectiles: &f{types}",
                    "{type}", type, "{types}", String.join(", ", PROJECTILES.keySet()));
            return 0;
        }
        try {
            if (ride) platform.runAt(source, at.world, x, y, z, "ride " + platform.name(player) + " mount @e[tag=" + tag + ",limit=1]");
        } catch (IllegalArgumentException refused) {
            say(platform, source, "error.generic", "{prefix} &c{message}", "{message}", refused.getMessage());
        } finally {
            try {
                platform.runAt(source, at.world, x, y, z, "tag @e[tag=" + tag + "] remove " + tag);
            } catch (IllegalArgumentException ignored) {
                // Nothing left to untag: the projectile already hit.
            }
        }
        return 1;
    }

    /**
     * Motion along the look, the acceleration fireballs keep (power before 1.20.5, acceleration_power after;
     * each version ignores the other), the thrower as owner and arrows that cannot be picked up.
     */
    static String projectileNbt(double[] look, double speed, UUID owner, String tag) {
        long most = owner.getMostSignificantBits();
        long least = owner.getLeastSignificantBits();
        return "{Motion:[" + decimal(look[0] * speed) + "," + decimal(look[1] * speed) + "," + decimal(look[2] * speed) + "]"
                + ",power:[" + decimal(look[0] * 0.1D) + "," + decimal(look[1] * 0.1D) + "," + decimal(look[2] * 0.1D) + "]"
                + ",acceleration_power:0.1d,pickup:0b"
                + ",Owner:[I;" + (int) (most >> 32) + "," + (int) most + "," + (int) (least >> 32) + "," + (int) least + "]"
                + ",Tags:[\"" + tag + "\"]}";
    }

    /** The unit look vector for a yaw and pitch, as Minecraft computes it. */
    static double[] direction(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double horizontal = Math.cos(pitchRad);
        return new double[]{-Math.sin(yawRad) * horizontal, -Math.sin(pitchRad), Math.cos(yawRad) * horizontal};
    }

    // -- /skull [owner] [player] ------------------------------------------------------------------

    private static <S, P> int skull(NativePlatform<S, P> platform, S source, String owner, String recipientName) {
        if (recipientName != null && !NativeHelpCommands.permitted(platform, source, "allium.skull.others")) {
            say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
            return 0;
        }
        P recipient = recipientName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, recipientName);
        if (recipient == null) return 0;
        String skullOwner = owner == null ? platform.name(recipient) : owner;
        if (!PLAYER_NAME.matcher(skullOwner).matches()) {
            say(platform, source, "utility.skull-invalid", "{prefix} &cInvalid skull owner &f{owner}&c.", "{owner}", skullOwner);
            return 0;
        }
        P sender = platform.playerOrNull(source);
        if (sender != null && platform.id(sender).equals(platform.id(recipient))
                && "minecraft:player_head".equals(platform.heldItemId(sender))) {
            Boolean hasOwner = platform.heldSkullHasOwner(sender);
            if (hasOwner == null) return unsupported(platform, source);
            if (hasOwner && !NativeHelpCommands.permitted(platform, source, "allium.skull.modify")) {
                say(platform, source, "utility.skull-modify-denied", "{prefix} &cYou don't have permission to change this head's owner.");
                return 0;
            }
            if (!platform.setHeldSkullOwner(sender, skullOwner)) return unsupported(platform, source);
            say(platform, source, "utility.skull-changed", "{prefix} &aSet your held head's owner to &f{owner}&a.", "{owner}", skullOwner);
            return 1;
        }
        if (!NativeHelpCommands.permitted(platform, source, "allium.skull.spawn")) {
            say(platform, source, "utility.skull-spawn-denied", "{prefix} &cYou don't have permission to create a new head.");
            return 0;
        }
        Homes.Position at = platform.positionOf(recipient);
        String who = platform.name(recipient);
        // Item components from 1.20.5 (a name, then the older object form); SkullOwner before that.
        List<String> forms = Arrays.asList(
                "minecraft:player_head[minecraft:profile=\"" + skullOwner + "\"]",
                "minecraft:player_head[minecraft:profile={name:\"" + skullOwner + "\"}]",
                "minecraft:player_head{SkullOwner:\"" + skullOwner + "\"}");
        for (String item : forms) {
            try {
                Integer given = platform.runAt(source, at.world, at.x, at.y, at.z, "give " + who + " " + item + " 1");
                if (given == null) return unsupported(platform, source);
                say(platform, source, "utility.skull-given", "{prefix} &aGave &f{owner}&a's head to &f{player}&a.",
                        "{owner}", skullOwner, "{player}", who);
                return 1;
            } catch (IllegalArgumentException refused) {
                // This game version reads another form; try the next.
            }
        }
        return unsupported(platform, source);
    }

    // -- helpers ----------------------------------------------------------------------------------

    private static <S, P> UUID senderId(NativePlatform<S, P> platform, S source) {
        P sender = platform.playerOrNull(source);
        return sender == null ? null : platform.id(sender);
    }

    private static boolean isNumber(String text) {
        try {
            Double.parseDouble(text);
            return true;
        } catch (NumberFormatException notNumber) {
            return false;
        }
    }

    /** Four decimals, never "-0.0000". */
    private static String decimal(double value) {
        return String.format(Locale.ROOT, "%.4fd", Math.round(value * 10000.0D) / 10000.0D + 0.0D);
    }

    private static String coordinate(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String one(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
