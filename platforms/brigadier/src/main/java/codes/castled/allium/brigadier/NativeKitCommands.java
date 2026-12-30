package codes.castled.allium.brigadier;

import codes.castled.allium.item.ProviderKey;
import codes.castled.allium.item.spec.GiveSpec;
import codes.castled.allium.item.spec.ItemReference;
import codes.castled.allium.item.spec.ItemSpecLexer;
import codes.castled.allium.item.spec.ItemSpecParser;
import codes.castled.allium.item.spec.MetaToken;
import codes.castled.allium.item.spec.RawItemData;
import codes.castled.allium.portable.LegacyEnchantments;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.restart.RestartTiming;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * Kits on native Fabric and NeoForge 1.20.1+, from the same {@code plugins/Allium/kits/*.yml} files and
 * item specs as Paper ({@code "minecraft:stone_sword 1 unbreaking:1"}): {@code /kit}, {@code /kits},
 * {@code /showkit}, {@code /createkit}, {@code /delkit} and {@code /kitreset}. Items are handed out with
 * vanilla's {@code /give} in the item syntax the game version reads, so modded items work too; names,
 * lore, enchantments, {@code unbreakable} and raw {@code [components]} or {@code {nbt}} are supported.
 * A kit needs {@code allium.kits.<name>} (LuckPerms) or operator status, as on Paper.
 */
public final class NativeKitCommands {
    static final Pattern VALID_NAME = Pattern.compile("^[a-z0-9_-]{1,32}$");
    static final String DIRECTORY = "kits";
    static final String CLAIMS = "kit-claims.properties";
    private static final Object LOCK = new Object();

    /** A kit file. */
    static final class Kit {
        final String name;
        final boolean enabled;
        final long cooldownSeconds;
        final boolean oneTime;
        final BigDecimal cost;
        final List<String> items;

        Kit(String name, boolean enabled, long cooldownSeconds, boolean oneTime, BigDecimal cost, List<String> items) {
            this.name = name;
            this.enabled = enabled;
            this.cooldownSeconds = cooldownSeconds;
            this.oneTime = oneTime;
            this.cost = cost;
            this.items = items;
        }
    }

    /** One stack to hand out: the /give item forms to try, newest syntax first, and how many. */
    static final class Delivery {
        final String id;
        final String displayName;
        final List<String> forms;
        final int amount;

        Delivery(String id, String customName, List<String> forms, int amount) {
            this.id = id;
            this.displayName = NativeNames.item(id, customName);
            this.forms = forms;
            this.amount = amount;
        }
    }

    private NativeKitCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        SuggestionProvider<S> kitNames = (ctx, builder) -> {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            for (String name : load(platform.dataDirectory(ctx.getSource())).keySet()) {
                if (name.startsWith(typed)) builder.suggest(name);
            }
            return builder.buildFuture();
        };
        LiteralArgumentBuilder<S> kit = LiteralArgumentBuilder.<S>literal("allium:kit")
                .executes(ctx -> list(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("kit", StringArgumentType.word())
                        .suggests(kitNames)
                        .executes(ctx -> claim(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .requires(platform.gamemasterRequirement())
                                .suggests(onlinePlayers)
                                .executes(ctx -> claim(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit"),
                                        StringArgumentType.getString(ctx, "player")))));
        NativeCommandTree.register(dispatcher, kit, "kit");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:kits")
                .executes(ctx -> list(platform, ctx.getSource())), "kits");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:showkit")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("kit", StringArgumentType.word())
                        .suggests(kitNames)
                        .executes(ctx -> show(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit")))), "showkit");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:createkit")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> create(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "args").trim().split("\\s+")))),
                "createkit", "ck", "kc", "createk", "kitcreate");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:delkit")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("kit", StringArgumentType.word())
                        .suggests(kitNames)
                        .executes(ctx -> delete(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit")))),
                "delkit", "deletekit", "remkit", "rmkit");

        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:kitreset")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("kit", StringArgumentType.word())
                        .suggests(kitNames)
                        .executes(ctx -> reset(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit"), null))
                        .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                                .suggests(onlinePlayers)
                                .executes(ctx -> reset(platform, ctx.getSource(), StringArgumentType.getString(ctx, "kit"),
                                        StringArgumentType.getString(ctx, "player"))))),
                "kitreset", "kitr", "resetkit");
    }

    // -- /kit, /kits, /showkit --------------------------------------------------------------------

    private static <S, P> int list(NativePlatform<S, P> platform, S source) {
        P player = platform.playerOrNull(source);
        List<String> names = new ArrayList<String>();
        for (Kit kit : load(platform.dataDirectory(source)).values()) {
            if (kit.enabled && (player == null || mayClaim(platform, source, player, kit.name))) names.add(kit.name);
        }
        if (names.isEmpty()) {
            say(platform, source, "kit.none", "{prefix} &cNo kits available.");
            return 0;
        }
        say(platform, source, "kit.list", "{prefix} &fKits: &d{kits}", "{kits}", String.join(", ", names));
        return names.size();
    }

    private static <S, P> int show(NativePlatform<S, P> platform, S source, String name) {
        Kit kit = load(platform.dataDirectory(source)).get(name.toLowerCase(Locale.ROOT));
        if (kit == null) return notFound(platform, source, name);
        List<Delivery> preview;
        try {
            preview = deliveries(kit);
        } catch (IllegalArgumentException invalid) {
            return invalid(platform, source, kit, invalid.getMessage());
        }
        say(platform, source, "kit.show-header", "{prefix} &fKit &e{name} &7({count} item(s)):",
                "{name}", kit.name, "{count}", Integer.toString(preview.size()));
        for (Delivery item : preview) {
            say(platform, source, "kit.show-entry", "&7- &f{amount}x {item}",
                    "{amount}", Integer.toString(item.amount), "{item}", item.displayName);
        }
        return 1;
    }

    private static <S, P> int claim(NativePlatform<S, P> platform, S source, String name, String targetName) {
        P sender = platform.playerOrNull(source);
        P target = targetName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        boolean self = sender != null && platform.id(sender).equals(platform.id(target));
        Kit kit = load(platform.dataDirectory(source)).get(name.toLowerCase(Locale.ROOT));
        if (kit == null || !kit.enabled) return notFound(platform, source, name);
        if (self && !mayClaim(platform, source, target, kit.name)) {
            say(platform, source, "kit.no-permission", "{prefix} &cYou don't have permission to claim kit &f{name}&c.", "{name}", kit.name);
            return 0;
        }
        UUID id = platform.id(target);
        long now = System.currentTimeMillis();
        Properties claims = claims(platform.dataDirectory(source));
        String claimKey = id + "." + kit.name;
        boolean bypass = platform.isGamemaster(source) && !self;
        if (!bypass && claims.containsKey(claimKey)) {
            long last = Long.parseLong(claims.getProperty(claimKey, "0"));
            if (kit.oneTime) {
                say(platform, source, "kit.one-time-claimed", "{prefix} &cYou have already claimed one-time kit &f{name}&c.", "{name}", kit.name);
                return 0;
            }
            long readyAt = last + kit.cooldownSeconds * 1000L;
            if (kit.cooldownSeconds > 0 && readyAt > now) {
                say(platform, source, "kit.cooldown", "{prefix} &cKit &f{name} &con cooldown. Wait &f{time}&c.",
                        "{name}", kit.name, "{time}", RestartTiming.format((readyAt - now + 999L) / 1000L));
                return 0;
            }
        }
        List<Delivery> deliveries;
        try {
            deliveries = deliveries(kit);
        } catch (IllegalArgumentException invalid) { // ItemSpecException included
            return invalid(platform, source, kit, invalid.getMessage());
        }
        String who = platform.name(target);
        List<String> commands = new ArrayList<String>();
        int slots = 0;
        for (Delivery delivery : deliveries) {
            String chosen = null;
            for (String form : delivery.forms) {
                String command = "give " + who + " " + form + " " + delivery.amount;
                Boolean parses = platform.canRun(source, command);
                if (parses == null) return unsupported(platform, source);
                if (parses) {
                    chosen = command;
                    break;
                }
            }
            if (chosen == null) return invalid(platform, source, kit, "this game cannot read " + delivery.forms.get(0));
            commands.add(chosen);
            Integer stack = platform.maxStackSize(source, delivery.id);
            int per = stack == null || stack < 1 ? 64 : stack;
            slots += (delivery.amount + per - 1) / per;
        }
        Integer free = platform.freeSlots(target);
        if (free == null) return unsupported(platform, source);
        if (free < slots) {
            say(platform, source, "kit.full", "{prefix} &cYour inventory cannot hold all items from kit &f{name}&c; nothing was given.",
                    "{name}", kit.name);
            return 0;
        }
        boolean paid = kit.cost.signum() > 0 && !bypass;
        NativeEconomyBackend economy = null;
        if (paid) {
            economy = platform.economyBackend(source);
            if (!self || economy == null) {
                say(platform, source, "kit.paid-denied", "{prefix} &cPaid kit &f{name} &crequires a self claim and an available economy.",
                        "{name}", kit.name);
                return 0;
            }
            if (economy.takeBalance(id, who, kit.cost) == null) {
                say(platform, source, "kit.cost-refused", "{prefix} &cYou cannot pay for that kit.");
                return 0;
            }
        }
        for (String command : commands) {
            try {
                platform.runAsServer(source, command);
            } catch (IllegalArgumentException refused) {
                if (paid) economy.addBalance(id, who, kit.cost);
                say(platform, source, "kit.failed", "{prefix} &cKit delivery is unavailable right now; nothing was given or consumed.");
                return 0;
            }
        }
        synchronized (LOCK) {
            Properties latest = claims(platform.dataDirectory(source));
            latest.setProperty(claimKey, Long.toString(now));
            saveClaims(platform.dataDirectory(source), latest);
        }
        if (self) {
            say(platform, source, "kit.received", "{prefix} &aReceived kit &f{name}&a.", "{name}", kit.name);
        } else {
            say(platform, source, "kit.given", "{prefix} &aGave kit &f{name} &ato &f{player}&a.", "{name}", kit.name, "{player}", who);
            tell(platform, source, target, "kit.received", "{prefix} &aReceived kit &f{name}&a.", "{name}", kit.name);
        }
        return 1;
    }

    private static <S, P> boolean mayClaim(NativePlatform<S, P> platform, S source, P player, String kit) {
        boolean op = platform.isGamemasterPlayer(player);
        UUID id = platform.id(player);
        Boolean exact = NativePermissions.check(id, "allium.kits." + kit);
        if (exact != null) return exact;
        return NativePermissions.has(id, "allium.kits.*", op);
    }

    // -- /createkit, /delkit, /kitreset -----------------------------------------------------------

    private static <S, P> int create(NativePlatform<S, P> platform, S source, String[] args) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        if (args.length < 1 || args.length > 3) return usage(platform, source, "/createkit <name> [cooldown] [once]");
        String name = args[0].toLowerCase(Locale.ROOT);
        if (!VALID_NAME.matcher(name).matches()) {
            say(platform, source, "kit.name-invalid", "{prefix} &cUse 1-32 lowercase letters, digits, underscores or hyphens for the kit name.");
            return 0;
        }
        long cooldown = 0;
        boolean once = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("once") || args[i].equalsIgnoreCase("onetime")) once = true;
            else if (i == 1 && args[i].matches("[0-9]{1,10}")) cooldown = Long.parseLong(args[i]);
            else if (i == 1) {
                try {
                    cooldown = RestartTiming.delaySeconds(args[i]);
                } catch (IllegalArgumentException invalid) {
                    say(platform, source, "error.number-invalid", "{prefix} &c'{input}' is not a valid number.", "{input}", args[i]);
                    return 0;
                }
            } else return usage(platform, source, "/createkit <name> [cooldown] [once]");
        }
        Path file = platform.dataDirectory(source).resolve(DIRECTORY).resolve(name + ".yml");
        if (Files.exists(file)) {
            say(platform, source, "kit.already-exists", "{prefix} &cKit &f{name} &calready exists. Delete it first with &f/delkit {name}&c.",
                    "{name}", name);
            return 0;
        }
        List<String> items = platform.storageItemSpecs(player);
        if (items == null) return unsupported(platform, source);
        if (items.isEmpty()) {
            say(platform, source, "kit.create-empty", "{prefix} &cPut at least one item in your storage inventory before running &f/createkit&c.");
            return 0;
        }
        List<String> lines = new ArrayList<String>();
        lines.add("# Created with /createkit by " + platform.name(player) + ".");
        lines.add("name: " + name);
        lines.add("enabled: true");
        lines.add("cooldown-seconds: " + cooldown);
        lines.add("one-time: " + once);
        lines.add("cost: '0.00'");
        lines.add("items:");
        for (String item : items) lines.add("  - '" + item.replace("'", "''") + "'");
        try {
            Files.createDirectories(file.getParent());
            NativeYaml.writeAtomically(file, lines);
        } catch (IOException failed) {
            say(platform, source, "kit.failed", "{prefix} &cKit delivery is unavailable right now; nothing was given or consumed.");
            return 0;
        }
        say(platform, source, "kit.created", "{prefix} &aCreated kit &f{name} &awith &f{items} &aitem stack(s).",
                "{name}", name, "{items}", Integer.toString(items.size()));
        return 1;
    }

    private static <S, P> int delete(NativePlatform<S, P> platform, S source, String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!VALID_NAME.matcher(lower).matches() || !load(platform.dataDirectory(source)).containsKey(lower)) {
            return notFound(platform, source, name);
        }
        try {
            Files.deleteIfExists(platform.dataDirectory(source).resolve(DIRECTORY).resolve(lower + ".yml"));
        } catch (IOException failed) {
            return notFound(platform, source, name);
        }
        say(platform, source, "kit.deleted", "{prefix} &aDeleted kit &f{name}&a.", "{name}", lower);
        return 1;
    }

    private static <S, P> int reset(NativePlatform<S, P> platform, S source, String name, String targetName) {
        P target = targetName == null ? requirePlayer(platform, source) : resolvePlayer(platform, source, targetName);
        if (target == null) return 0;
        String lower = name.toLowerCase(Locale.ROOT);
        if (!load(platform.dataDirectory(source)).containsKey(lower)) return notFound(platform, source, name);
        String key = platform.id(target) + "." + lower;
        boolean had;
        synchronized (LOCK) {
            Properties claims = claims(platform.dataDirectory(source));
            had = claims.remove(key) != null;
            if (had) saveClaims(platform.dataDirectory(source), claims);
        }
        P sender = platform.playerOrNull(source);
        boolean self = sender != null && platform.id(sender).equals(platform.id(target));
        if (!had) {
            say(platform, source, "kit.reset-none", "{prefix} &7{player} has no recorded cooldown for kit &f{name}&7.",
                    "{player}", platform.name(target), "{name}", lower);
            return 0;
        }
        if (self) say(platform, source, "kit.reset-self", "{prefix} &aCleared your cooldown for kit &f{name}&a.", "{name}", lower);
        else say(platform, source, "kit.reset-other", "{prefix} &aCleared &f{player}&a's cooldown for kit &f{name}&a.",
                "{player}", platform.name(target), "{name}", lower);
        return 1;
    }

    // -- kit files --------------------------------------------------------------------------------

    /** Every readable kit, by name; the bundled starter kit is written the first time the folder is missing. */
    static Map<String, Kit> load(Path dataDirectory) {
        Path directory = dataDirectory.resolve(DIRECTORY);
        Map<String, Kit> kits = new TreeMap<String, Kit>();
        if (!Files.isDirectory(directory)) installDefaults(directory);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.yml")) {
            for (Path file : files) {
                String stem = file.getFileName().toString().replaceFirst("\\.yml$", "").toLowerCase(Locale.ROOT);
                try {
                    Kit kit = read(stem, NativeYaml.load(file));
                    if (kit != null) kits.put(kit.name, kit);
                } catch (IOException | RuntimeException unreadable) {
                    System.err.println("[Allium] Skipping kit file " + file.getFileName() + ": " + unreadable.getMessage());
                }
            }
        } catch (IOException unreadable) {
            return kits;
        }
        return kits;
    }

    static Kit read(String stem, NativeYaml yaml) {
        String name = yaml.getString("name", stem).trim().toLowerCase(Locale.ROOT);
        if (!VALID_NAME.matcher(name).matches() || !name.equals(stem)) return null;
        BigDecimal cost = new BigDecimal(yaml.getString("cost", "0.00").trim()).setScale(2, BigDecimal.ROUND_HALF_UP);
        return new Kit(name, yaml.getBoolean("enabled", true), Math.max(0L, yaml.getLong("cooldown-seconds", 0L)),
                yaml.getBoolean("one-time", false), cost, new ArrayList<String>(yaml.getStringList("items")));
    }

    private static void installDefaults(Path directory) {
        ClassLoader loader = NativeKitCommands.class.getClassLoader();
        InputStream bundled = loader.getResourceAsStream("allium-defaults/kits/starter.yml");
        if (bundled == null) bundled = loader.getResourceAsStream("kits/starter.yml"); // the Paper plugin's layout
        try (InputStream starter = bundled) {
            Files.createDirectories(directory);
            if (starter != null) Files.copy(starter, directory.resolve("starter.yml"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failed) {
            System.err.println("[Allium] Could not write the starter kit: " + failed.getMessage());
        }
    }

    private static Properties claims(Path dataDirectory) {
        Properties claims = new Properties();
        Path file = dataDirectory.resolve(CLAIMS);
        if (!Files.isRegularFile(file)) return claims;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            claims.load(reader);
        } catch (IOException unreadable) {
            System.err.println("[Allium] Could not read " + CLAIMS + ": " + unreadable.getMessage());
        }
        return claims;
    }

    private static void saveClaims(Path dataDirectory, Properties claims) {
        Path file = dataDirectory.resolve(CLAIMS);
        try {
            Files.createDirectories(dataDirectory);
            Path tmp = Files.createTempFile(dataDirectory, "kit-claims-", ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                claims.store(writer, "When each player last claimed each kit (epoch milliseconds).");
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failed) {
            System.err.println("[Allium] Could not save " + CLAIMS + ": " + failed.getMessage());
        }
    }

    // -- item specs to /give ----------------------------------------------------------------------

    private static List<Delivery> deliveries(Kit kit) {
        List<Delivery> out = new ArrayList<Delivery>();
        for (String item : kit.items) out.addAll(deliveries(item));
        return out;
    }

    /** The stacks one kit item spec hands out. */
    static List<Delivery> deliveries(String spec) {
        GiveSpec parsed = new ItemSpecParser(false).parse(spec);
        List<Delivery> out = new ArrayList<Delivery>();
        for (ItemReference reference : parsed.items()) {
            out.add(delivery(reference, parsed.tokens(), parsed.amount().orElse(1)));
        }
        return out;
    }

    /** Same component and NBT forms for kits, /i and /allium:give. */
    static Delivery delivery(ItemReference reference, List<MetaToken> tokens, int defaultAmount) {
        Map<String, Integer> enchantments = new LinkedHashMap<String, Integer>();
        String name = null;
        List<String> lore = new ArrayList<String>();
        boolean unbreakable = false;
        for (MetaToken token : tokens) {
            String key = token.key();
            if (key.equals("name")) name = text(required(token), token.quoted());
            else if (key.equals("lore")) {
                for (String line : ItemSpecLexer.splitTopLevel(required(token), '|')) {
                    lore.add(text(ItemSpecLexer.unquote(line), token.quoted() || ItemSpecLexer.isQuoted(line)));
                }
            } else if (key.equals("unbreakable")) unbreakable = true;
            else if (Arrays.asList("owner", "potion", "effect", "color", "spawner", "variant", "legacy-effect").contains(key)) {
                throw new IllegalArgumentException(key + ": is not supported on this server; use raw [components] instead");
            } else {
                int level;
                try {
                    level = Integer.parseInt(required(token));
                } catch (NumberFormatException notLevel) {
                    throw new IllegalArgumentException("unknown token '" + key + "'; use name, lore, unbreakable or an enchantment such as sharpness:5");
                }
                enchantments.put(key.contains(":") ? key : "minecraft:" + LegacyEnchantments.modern(key), level);
            }
        }
        ProviderKey key = reference.key();
        if (Arrays.asList(ProviderKey.ALLIUM, ProviderKey.NEXO, ProviderKey.ORAXEN, ProviderKey.CRAFTENGINE).contains(key.provider())) {
            throw new IllegalArgumentException(key.provider() + " items exist only on Paper");
        }
        String id = key.asString();
        return new Delivery(id, name, forms(id, reference.raw().orElse(null), enchantments, name, lore, unbreakable),
                reference.amount().orElse(defaultAmount));
    }

    /**
     * Gives the target one item in the first of {@code forms} this game reads: true when it was given,
     * false when none parses or the give failed, null when this loader cannot run or check commands.
     */
    static <S, P> Boolean giveOne(NativePlatform<S, P> platform, S source, P target, List<String> forms) {
        for (String form : forms) {
            String command = "give " + platform.name(target) + " " + form + " 1";
            Boolean parses = platform.canRun(source, command);
            if (parses == null) return null;
            if (!parses) continue;
            Integer given = platform.runAsServer(source, command);
            if (given == null) return null;
            return given > 0;
        }
        return false;
    }

    /** The /give item argument in each game version's syntax: 1.21.5+, then 1.20.5-1.21.4, then before 1.20.5. */
    static List<String> forms(String id, RawItemData raw, Map<String, Integer> enchantments, String name, List<String> lore,
                              boolean unbreakable) {
        boolean extras = !enchantments.isEmpty() || name != null || !lore.isEmpty() || unbreakable;
        List<String> forms = new ArrayList<String>();
        if (!extras) {
            forms.add(raw == null ? id : id + raw.text());
            return forms;
        }
        if (raw == null || raw.kind() == RawItemData.Kind.COMPONENTS) {
            List<String> modern = new ArrayList<String>();
            List<String> older = new ArrayList<String>();
            if (!enchantments.isEmpty()) {
                StringBuilder levels = new StringBuilder();
                for (Map.Entry<String, Integer> entry : enchantments.entrySet()) {
                    if (levels.length() > 0) levels.append(',');
                    levels.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
                }
                modern.add("minecraft:enchantments={" + levels + "}");
                older.add("minecraft:enchantments={levels:{" + levels + "}}");
            }
            if (name != null) {
                modern.add("minecraft:custom_name=" + json(name));
                older.add("minecraft:custom_name='" + snbtQuote(json(name)) + "'");
            }
            if (!lore.isEmpty()) {
                StringBuilder now = new StringBuilder();
                StringBuilder before = new StringBuilder();
                for (String line : lore) {
                    if (now.length() > 0) {
                        now.append(',');
                        before.append(',');
                    }
                    now.append(json(line));
                    before.append('\'').append(snbtQuote(json(line))).append('\'');
                }
                modern.add("minecraft:lore=[" + now + "]");
                older.add("minecraft:lore=[" + before + "]");
            }
            if (unbreakable) {
                modern.add("minecraft:unbreakable={}");
                older.add("minecraft:unbreakable={}");
            }
            forms.add(id + components(raw, modern));
            forms.add(id + components(raw, older));
        }
        if (raw == null || raw.kind() == RawItemData.Kind.NBT) {
            List<String> nbt = new ArrayList<String>();
            if (!enchantments.isEmpty()) {
                StringBuilder list = new StringBuilder();
                for (Map.Entry<String, Integer> entry : enchantments.entrySet()) {
                    if (list.length() > 0) list.append(',');
                    list.append("{id:\"").append(LegacyEnchantments.before1205(entry.getKey())).append("\",lvl:").append(entry.getValue()).append("s}");
                }
                nbt.add("Enchantments:[" + list + "]");
            }
            if (name != null || !lore.isEmpty()) {
                List<String> display = new ArrayList<String>();
                if (name != null) display.add("Name:'" + snbtQuote(json(name)) + "'");
                if (!lore.isEmpty()) {
                    StringBuilder lines = new StringBuilder();
                    for (String line : lore) {
                        if (lines.length() > 0) lines.append(',');
                        lines.append('\'').append(snbtQuote(json(line))).append('\'');
                    }
                    display.add("Lore:[" + lines + "]");
                }
                nbt.add("display:{" + String.join(",", display) + "}");
            }
            if (unbreakable) nbt.add("Unbreakable:1b");
            String body = String.join(",", nbt);
            if (raw == null) forms.add(id + "{" + body + "}");
            else {
                String inner = raw.text().substring(1, raw.text().length() - 1).trim();
                forms.add(id + "{" + inner + (inner.isEmpty() ? "" : ",") + body + "}");
            }
        }
        return forms;
    }

    private static String components(RawItemData raw, List<String> added) {
        String body = String.join(",", added);
        if (raw == null) return "[" + body + "]";
        String inner = raw.text().substring(1, raw.text().length() - 1).trim();
        return "[" + inner + (inner.isEmpty() ? "" : ",") + body + "]";
    }

    /** Text as a JSON text component, not in the italics the game gives names and lore. */
    static String json(String legacy) {
        StringBuilder out = new StringBuilder("{\"text\":\"");
        for (char c : legacy.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append("\",\"italic\":false}").toString();
    }

    private static String snbtQuote(String text) {
        return text.replace("\\", "\\\\").replace("'", "\\'");
    }

    /** As on Paper: underscores are spaces unless the value was quoted, and & colour codes apply. */
    private static String text(String value, boolean quoted) {
        return NativePlayerInfo.translateColorCodes(quoted ? value : value.replace('_', ' '));
    }

    private static String required(MetaToken token) {
        if (token.value() == null) throw new IllegalArgumentException(token.key() + " needs a value (" + token.key() + ":...)");
        return token.value();
    }

    // -- replies ----------------------------------------------------------------------------------

    private static <S, P> int notFound(NativePlatform<S, P> platform, S source, String name) {
        say(platform, source, "kit.not-found", "{prefix} &cKit &f{name} &cnot found.", "{name}", name);
        return 0;
    }

    private static <S, P> int invalid(NativePlatform<S, P> platform, S source, Kit kit, String reason) {
        say(platform, source, "kit.invalid", "{prefix} &cKit &f{name} &chas an invalid item definition: &f{reason}",
                "{name}", kit.name, "{reason}", String.valueOf(reason));
        return 0;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source, String usage) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", usage);
        return 0;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
