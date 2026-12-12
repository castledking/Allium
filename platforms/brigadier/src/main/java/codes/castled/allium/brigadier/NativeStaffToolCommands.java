package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.xp.Experience;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.Locale;
import java.util.Optional;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Staff tools on native Fabric and NeoForge: {@code /exp} (vanilla keeps {@code /xp}), {@code /more},
 * {@code /invsee}, {@code /break} and {@code /spawnmob}. Everyone may read their own experience; the
 * rest is for operators (permission level 2), as their Bukkit permissions default to op.
 */
public final class NativeStaffToolCommands {
    /** How far {@code /break} reaches, as on Bukkit. */
    static final int BREAK_REACH = 6;
    /** How far {@code /spawnmob} looks for the block to spawn on. */
    static final int SPAWN_REACH = 64;

    private NativeStaffToolCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> xp = LiteralArgumentBuilder.<S>literal("allium:xp")
                .executes(ctx -> showExperience(platform, ctx.getSource(), null))
                .then(change(platform, onlinePlayers, "give"))
                .then(change(platform, onlinePlayers, "take"))
                .then(change(platform, onlinePlayers, "set"))
                .then(LiteralArgumentBuilder.<S>literal("reset").requires(platform.gamemasterRequirement())
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> changeExperience(platform, ctx.getSource(), "reset",
                                        StringArgumentType.getString(ctx, "player"), "0", null))))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.gamemasterRequirement())
                        .suggests(onlinePlayers)
                        .executes(ctx -> showExperience(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, xp, "xp", "exp");

        LiteralArgumentBuilder<S> more = LiteralArgumentBuilder.<S>literal("allium:more")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> more(platform, ctx.getSource(), null, null))
                .then(RequiredArgumentBuilder.<S, String>argument("amount", StringArgumentType.word())
                        .executes(ctx -> more(platform, ctx.getSource(), StringArgumentType.getString(ctx, "amount"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> more(platform, ctx.getSource(), StringArgumentType.getString(ctx, "amount"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, more, "more");

        LiteralArgumentBuilder<S> invsee = LiteralArgumentBuilder.<S>literal("allium:invsee")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .executes(ctx -> invsee(platform, ctx.getSource(), StringArgumentType.getString(ctx, "player"))));
        NativeCommandTree.register(dispatcher, invsee, "invsee");

        LiteralArgumentBuilder<S> breakBlock = LiteralArgumentBuilder.<S>literal("allium:break")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> breakBlock(platform, ctx.getSource()));
        NativeCommandTree.register(dispatcher, breakBlock, "break");

        // One greedy argument: an unquoted Brigadier word cannot hold the ':' of a namespaced id (modded mobs).
        LiteralArgumentBuilder<S> spawnMob = LiteralArgumentBuilder.<S>literal("allium:spawnmob")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("mob", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining();
                            String[] words = typed.trim().split("\\s+");
                            if (words.length == 2 && typed.endsWith(" ") || words.length == 3 && !typed.endsWith(" ")) {
                                return onlinePlayers.getSuggestions(ctx, builder.createOffset(builder.getStart() + typed.lastIndexOf(' ') + 1));
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> {
                            String[] words = StringArgumentType.getString(ctx, "mob").trim().split("\\s+");
                            if (words.length > 3) {
                                say(platform, ctx.getSource(), "error.invalid-args", "{prefix} &cUsage: &f{usage}",
                                        "{usage}", "/spawnmob <mob> [amount] [player]");
                                return 0;
                            }
                            return spawnMob(platform, ctx.getSource(), words[0], words.length > 1 ? words[1] : "1",
                                    words.length > 2 ? words[2] : null);
                        }));
        NativeCommandTree.register(dispatcher, spawnMob, "spawnmob", "mob");
    }

    // -- /exp -------------------------------------------------------------------------------------

    private static <S, P> LiteralArgumentBuilder<S> change(NativePlatform<S, P> platform, SuggestionProvider<S> onlinePlayers,
                                                           String action) {
        SuggestionProvider<S> units = (ctx, builder) -> {
            for (String unit : new String[]{"levels", "points"}) if (unit.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(unit);
            return builder.buildFuture();
        };
        return LiteralArgumentBuilder.<S>literal(action).requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .suggests(onlinePlayers)
                        .then(RequiredArgumentBuilder.<S, String>argument("amount", StringArgumentType.word())
                                .executes(ctx -> changeExperience(platform, ctx.getSource(), action,
                                        StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "amount"), null))
                                .then(RequiredArgumentBuilder.<S, String>argument("unit", StringArgumentType.word())
                                        .suggests(units)
                                        .executes(ctx -> changeExperience(platform, ctx.getSource(), action,
                                                StringArgumentType.getString(ctx, "player"), StringArgumentType.getString(ctx, "amount"),
                                                StringArgumentType.getString(ctx, "unit"))))));
    }

    private static <S, P> int showExperience(NativePlatform<S, P> platform, S source, String name) {
        P target = name == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, name);
        if (target == null) return 0;
        Experience.State state = platform.experience(target);
        if (state == null) return unsupported(platform, source);
        P self = platform.playerOrNull(source);
        if (self != null && platform.id(self).equals(platform.id(target))) {
            say(platform, source, "utility.xp-self",
                    "{prefix} &7You have &f{points} &7experience points: level &f{level}&7, &f{next} &7more for the next level.",
                    values(platform, target, state));
        } else {
            say(platform, source, "utility.xp-other",
                    "{prefix} &f{player} &7has &f{points} &7experience points: level &f{level}&7, &f{next} &7more for the next level.",
                    values(platform, target, state));
        }
        return 1;
    }

    private static <S, P> int changeExperience(NativePlatform<S, P> platform, S source, String action, String name,
                                               String raw, String unit) {
        P target = resolvePlayer(platform, source, name);
        if (target == null) return 0;
        Experience.State before = platform.experience(target);
        if (before == null) return unsupported(platform, source);
        Optional<Experience.Amount> parsed = Experience.parse(raw, unit);
        if (!parsed.isPresent() || parsed.get().value() < 0) {
            say(platform, source, "utility.xp-invalid",
                    "{prefix} &f{input} &cis not an amount: use points like &f100 &cor levels like &f5L &c(up to level &f{max}&c).",
                    "{input}", raw, "{max}", Integer.toString(Experience.MAX_LEVEL));
            return 0;
        }
        Experience.Amount amount = parsed.get();
        if ("take".equals(action)) amount = new Experience.Amount(-amount.value(), amount.levels());
        Experience.State after = "set".equals(action) || "reset".equals(action)
                ? Experience.set(before, amount) : Experience.add(before, amount);
        if (!platform.setExperience(target, after)) return unsupported(platform, source);
        String[] values = values(platform, target, after);
        say(platform, source, "utility.xp-changed", "{prefix} &f{player} &anow has &f{points} &aexperience points (level &f{level}&a).", values);
        P self = platform.playerOrNull(source);
        if (self == null || !platform.id(self).equals(platform.id(target))) {
            tell(platform, source, target, "utility.xp-notify",
                    "{prefix} &7Your experience was changed: &f{points} &7points (level &f{level}&7).", values);
        }
        return 1;
    }

    private static <S, P> String[] values(NativePlatform<S, P> platform, P player, Experience.State state) {
        return new String[]{"{player}", platform.name(player), "{points}", Long.toString(state.total()),
                "{level}", Integer.toString(state.level()), "{next}", Integer.toString(state.toNextLevel())};
    }

    // -- /more ------------------------------------------------------------------------------------

    private static <S, P> int more(NativePlatform<S, P> platform, S source, String rawAmount, String name) {
        Integer requested = null;
        if (rawAmount != null) {
            try {
                requested = Integer.parseInt(rawAmount);
            } catch (NumberFormatException notANumber) {
                requested = null;
            }
            if (requested == null || requested < 1) {
                say(platform, source, "error.number-invalid", "{prefix} &c'{input}' is not a valid number.", "{input}", rawAmount);
                return 0;
            }
        }
        P target = name == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, name);
        if (target == null) return 0;
        int[] held = platform.heldStack(target);
        if (held == null) return unsupported(platform, source);
        if (held[0] == 0) {
            say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
            return 0;
        }
        int max = Math.max(1, held[1]);
        int amount = requested == null ? max : requested;
        if (requested == null && max <= 1 || amount > max) {
            say(platform, source, "utility.more-cannot-stack", "{prefix} &cThat item cannot be stacked above &f{max}&c.",
                    "{max}", Integer.toString(max));
            return 0;
        }
        if (!platform.setHeldCount(target, amount)) return unsupported(platform, source);
        P self = platform.playerOrNull(source);
        if (self != null && platform.id(self).equals(platform.id(target))) {
            say(platform, source, "utility.more-self", "{prefix} &aFilled held stack to &f{amount}&a.", "{amount}", Integer.toString(amount));
        } else {
            say(platform, source, "utility.more-other", "{prefix} &aFilled &f{player}&a's held stack to &f{amount}&a.",
                    "{player}", platform.name(target), "{amount}", Integer.toString(amount));
            tell(platform, source, target, "utility.more-self", "{prefix} &aFilled held stack to &f{amount}&a.",
                    "{amount}", Integer.toString(amount));
        }
        return amount;
    }

    // -- /invsee ----------------------------------------------------------------------------------

    private static <S, P> int invsee(NativePlatform<S, P> platform, S source, String name) {
        P viewer = requirePlayer(platform, source);
        if (viewer == null) return 0;
        P owner = resolvePlayer(platform, source, name);
        if (owner == null) return 0;
        if (platform.id(viewer).equals(platform.id(owner))) {
            say(platform, source, "moderation.invsee-self", "{prefix} &cThat is your own inventory.");
            return 0;
        }
        return platform.openMenu(viewer, "invsee", owner) ? 1 : unsupported(platform, source);
    }

    // -- /break -----------------------------------------------------------------------------------

    private static <S, P> int breakBlock(NativePlatform<S, P> platform, S source) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        int[] block = platform.targetBlock(player, BREAK_REACH);
        if (block == null) {
            say(platform, source, "utility.block-tool.no-target", "{prefix} &cLook at a nearby block first.");
            return 0;
        }
        Boolean broken = platform.breakBlock(player, block[0], block[1], block[2]);
        if (broken == null) return unsupported(platform, source);
        if (!broken) {
            say(platform, source, "utility.block-tool.denied", "{prefix} &cYou cannot change that block.");
            return 0;
        }
        return 1;
    }

    // -- /spawnmob --------------------------------------------------------------------------------

    /** The mob's namespaced id ({@code zombie} becomes {@code minecraft:zombie}), or null when it cannot be one. */
    static String mobId(String raw) {
        String id = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!id.contains(":")) id = "minecraft:" + id;
        return id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") ? id : null;
    }

    private static <S, P> int spawnMob(NativePlatform<S, P> platform, S source, String rawMob, String rawAmount, String name) {
        int amount;
        try {
            amount = Integer.parseInt(rawAmount);
        } catch (NumberFormatException notANumber) {
            amount = 0;
        }
        if (amount < 1) {
            say(platform, source, "spawnmob.invalid-amount", "{prefix} &cAmount must be a positive whole number.");
            return 0;
        }
        String id = mobId(rawMob);
        if (id == null || "minecraft:player".equals(id)) {
            say(platform, source, "spawnmob.invalid-mob", "{prefix} &cUnknown or unspawnable mob: &f{mob}&c.", "{mob}", rawMob);
            return 0;
        }
        Homes.Position at;
        if (name != null) {
            P target = resolvePlayer(platform, source, name);
            if (target == null) return 0;
            at = platform.positionOf(target);
        } else {
            P player = requirePlayer(platform, source);
            if (player == null) return 0;
            int[] block = platform.targetBlock(player, SPAWN_REACH);
            if (block == null) {
                say(platform, source, "utility.block-tool.no-target", "{prefix} &cLook at a nearby block first.");
                return 0;
            }
            at = new Homes.Position(platform.positionOf(player).world, block[0] + 0.5, block[1] + 1, block[2] + 0.5, 0F, 0F);
        }
        int limit = Math.max(1, Math.min(256, platform.config(source).raw().getInt("spawnmob.limit", 10)));
        if (amount > limit) {
            say(platform, source, "spawnmob.limit", "{prefix} &eAmount reduced to the server spawn limit (&f{limit}&e).",
                    "{limit}", Integer.toString(limit));
            amount = limit;
        }
        int spawned = 0;
        for (int i = 0; i < amount; i++) {
            Integer result;
            try {
                result = platform.runAt(source, at.world, at.x, at.y, at.z, "summon " + id + " ~ ~ ~");
            } catch (IllegalArgumentException refused) {
                break;
            }
            if (result == null) return unsupported(platform, source);
            if (result > 0) spawned++;
        }
        String label = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        if (spawned == 0) {
            say(platform, source, "spawnmob.invalid-mob", "{prefix} &cUnknown or unspawnable mob: &f{mob}&c.", "{mob}", label);
            return 0;
        }
        say(platform, source, "spawnmob.spawned", "{prefix} &aSpawned &f{count} &a{mob}&a.",
                "{count}", Integer.toString(spawned), "{mob}", label);
        return spawned;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
