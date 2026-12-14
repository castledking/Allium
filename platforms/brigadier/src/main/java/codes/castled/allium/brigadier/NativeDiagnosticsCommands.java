package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DiagnosticSearch;
import codes.castled.allium.portable.NativeDiagnostics;
import codes.castled.allium.portable.NativeMods;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeServerAccess;
import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeCommands.findPlayerSilently;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /checkperm [player] <permission>}, {@code /checkcommand [player] <command>} and
 * {@code /checkplaceholder [player] <text>} on Fabric and NeoForge, answering with the same lines
 * as the Bukkit plugin. Without LuckPerms a node falls back to its default, which for nodes no
 * Allium command names is operator status.
 */
public final class NativeDiagnosticsCommands {
    static final String PERM = "allium.checkperm";
    static final String PLACEHOLDER = "allium.checkplaceholder";
    private static final Pattern CODES = Pattern.compile("[&§]([0-9a-fk-orx#])", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPAN = Pattern.compile(
            "<click:(suggest_command|run_command):([^>]*)>(?:<hover:show_text:'([^']*)'>)?(.*?)(?:</hover>)?</click>"
                    + "|<hover:show_text:'([^']*)'>(.*?)</hover>");
    private static final Pattern TAGS = Pattern.compile("</?(?:click|hover)(?::[^>]*)?>");

    private NativeDiagnosticsCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        registerOne(dispatcher, platform, onlinePlayers, "checkperm", PERM, "/checkperm [player] <permission>");
        registerOne(dispatcher, platform, onlinePlayers, "checkcommand", PERM, "/checkcommand [player] <command>");
        registerOne(dispatcher, platform, onlinePlayers, "checkplaceholder", PLACEHOLDER, "/checkplaceholder [player] <text>");
        registerSearch(dispatcher, platform, "searchperm", PERM);
        registerSearch(dispatcher, platform, "searchcommand", PERM);
        registerSearch(dispatcher, platform, "searchplaceholder", PLACEHOLDER);
    }

    private static <S, P> void registerOne(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                           SuggestionProvider<S> onlinePlayers, String name, String permission, String usage) {
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.operatorPermission(permission))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> builder.getRemaining().indexOf(' ') < 0
                                ? onlinePlayers.getSuggestions(ctx, builder) : builder.buildFuture())
                        .executes(ctx -> run(dispatcher, platform, ctx.getSource(), name, usage,
                                StringArgumentType.getString(ctx, "arguments")))), name);
    }

    private static <S, P> void registerSearch(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                              String name, String permission) {
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:" + name)
                .requires(platform.operatorPermission(permission))
                .executes(ctx -> {
                    S source = ctx.getSource();
                    NativeMessages.line(platform, source, platform.config(source).format("error.invalid-args",
                            "{prefix} &cUsage: &f{usage}", "{usage}", "/" + name + " <keyword>"));
                    return 0;
                })
                .then(RequiredArgumentBuilder.<S, String>argument("keyword", StringArgumentType.greedyString())
                        .executes(ctx -> search(dispatcher, platform, ctx.getSource(), name,
                                StringArgumentType.getString(ctx, "keyword")))), name);
    }

    static <S, P> int run(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, String name,
                          String usage, String arguments) {
        String[] words = arguments.trim().isEmpty() ? new String[0] : arguments.trim().split("\\s+");
        P self = platform.playerOrNull(source);
        if (name.equals("checkplaceholder")) {
            if (words.length == 0) return usage(platform, source, usage);
            if (words.length == 1 && words[0].equalsIgnoreCase("list")) return list(platform, source);
            P named = words.length >= 2 ? exact(platform, source, words[0]) : null;
            P target = named != null ? named : self;
            if (target == null) return usage(platform, source, usage);
            String text = named == null ? arguments.trim() : arguments.trim().substring(words[0].length()).trim();
            return placeholder(platform, source, target, text);
        }
        if (words.length == 0 || words.length > 2) return usage(platform, source, usage);
        String asked = words[words.length - 1];
        P target;
        if (words.length == 2) {
            target = resolvePlayer(platform, source, words[0]);
            if (target == null) return 0;
        } else if (self != null) {
            target = self;
        } else if (name.equals("checkcommand")) {
            return command(dispatcher, platform, source, null, asked);
        } else {
            return usage(platform, source, usage);
        }
        if (name.equals("checkcommand") || asked.startsWith("/")) return command(dispatcher, platform, source, target, asked);
        return permission(dispatcher, platform, source, target, asked);
    }

    private static <S, P> int search(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source,
                                     String name, String keyword) {
        Collection<String> names = new ArrayList<>();
        switch (name) {
            case "searchperm":
                names.addAll(NativePermissions.builtInNodes());
                NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
                if (tree != null) names.addAll(tree.permissionNodes());
                break;
            case "searchcommand":
                for (CommandNode<S> node : dispatcher.getRoot().getChildren()) names.add("/" + node.getName());
                break;
            default:
                for (String id : platform.placeholderIds()) names.add("%" + id + "%");
                break;
        }
        List<String> matches = DiagnosticSearch.matches(names, keyword);
        String result = matches.isEmpty()
                ? platform.config(source).format("core.check-search.empty", "{prefix} &7No names match &f{keyword}&7.",
                        "{keyword}", keyword)
                : platform.config(source).format("core.check-search.results", "{prefix} &7Matches for &f{keyword} &7({shown}/{count}): &f{matches}",
                        "{keyword}", keyword, "{count}", Integer.toString(matches.size()),
                        "{shown}", Integer.toString(DiagnosticSearch.shownCount(matches)), "{matches}", DiagnosticSearch.shown(matches));
        NativeMessages.line(platform, source, result);
        return matches.isEmpty() ? 0 : 1;
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source, String usage) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", usage);
        return 0;
    }

    private static <S, P> P exact(NativePlatform<S, P> platform, S source, String name) {
        for (P player : platform.onlinePlayers(source)) {
            if (platform.name(player).equalsIgnoreCase(name)) return player;
        }
        return null;
    }

    // -- /checkperm ---------------------------------------------------------------------------------

    static <S, P> int permission(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, P target, String raw) {
        String node = raw.toLowerCase(Locale.ROOT);
        UUID id = platform.id(target);
        String name = platform.name(target);
        boolean operator = platform.isGamemasterPlayer(target);
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        Boolean registered = tree == null ? null : tree.defaultOf(node);
        Boolean verdict = NativePermissions.check(id, node);
        boolean value = verdict != null ? verdict : registered != null && registered || operator;
        say(platform, source, value ? "core.perm.has" : "core.perm.lacks",
                value ? "{prefix} &f{player} &ahas &f{permission}&a." : "{prefix} &f{player} &cdoes not have &f{permission}&c.",
                "{player}", name, "{permission}", node);
        String fallback = registered == null ? null : registered ? "true" : "op";
        if (verdict != null) {
            String command = "/lp user " + name + " permission check " + node;
            clickable(platform, source, NativeMessages.text(platform, source, "core.perm.luckperms",
                    " &8- &7LuckPerms decides it: <click:suggest_command:" + command + "><hover:show_text:'&7Click to fill in the command.'>&b"
                            + command + "</hover></click> &7shows why.",
                    "{player}", name, "{permission}", node));
        } else if (fallback != null) {
            say(platform, source, operator ? "core.perm.default-op" : "core.perm.default",
                    operator ? " &8- &7From its default (&f{default}&7); &f{player} &7is an op."
                            : " &8- &7From its default (&f{default}&7); &f{player} &7is not an op.",
                    "{default}", fallback, "{player}", name);
        } else {
            say(platform, source, "core.perm.unregistered", " &8- &7No plugin declares it and nothing sets it, so only ops have it.");
        }
        if (fallback != null) {
            say(platform, source, "core.perm.registered", " &8- &7Registered in code with the default &f{default}&7.", "{default}", fallback);
        }
        List<String> groups = NativePermissions.groups(id);
        if (!groups.isEmpty()) {
            say(platform, source, "core.perm.groups", " &8- &7Groups: &f{groups}", "{groups}", String.join(", ", groups));
        }
        return value ? 1 : 0;
    }

    /** Sends a line authored with {@code <click:...>} and {@code <hover:...>} spans as clickable text. */
    static <S, P> void clickable(NativePlatform<S, P> platform, S source, String authored) {
        NativeText line = new NativeText();
        appendAuthored(line, authored);
        NativeMessages.line(platform, source, line);
    }

    /**
     * Appends {@code authored} to {@code line}: each {@code <click:suggest_command|run_command:...>} span
     * (optionally wrapping {@code <hover:show_text:'...'>}) and each lone hover span becomes a part of
     * its own; other tags are dropped.
     */
    static void appendAuthored(NativeText line, String authored) {
        Matcher span = SPAN.matcher(authored);
        int at = 0;
        while (span.find()) {
            if (span.start() > at) line.append(TAGS.matcher(authored.substring(at, span.start())).replaceAll(""));
            if (span.group(1) != null) {
                line.append(TAGS.matcher(span.group(4)).replaceAll(""), span.group(2), span.group(1).equals("run_command"), hover(span.group(3)));
            } else {
                line.append(TAGS.matcher(span.group(6)).replaceAll(""), null, false, hover(span.group(5)));
            }
            at = span.end();
        }
        if (at < authored.length()) line.append(TAGS.matcher(authored.substring(at)).replaceAll(""));
    }

    private static String hover(String authored) {
        return authored == null ? null : TAGS.matcher(authored.replace("\\n", "\n")).replaceAll("");
    }

    /**
     * Whether {@code node} asks only for operator status. Allium's own wrappers are looked through, and
     * so is one another mod puts around every command (LuckPerms on NeoForge) when it keeps the
     * original in a single field.
     */
    @SuppressWarnings("unchecked")
    static <S, P> boolean operatorOnly(NativePlatform<S, P> platform, CommandNode<S> node) {
        Predicate<S> gamemaster = platform.gamemasterRequirement();
        Predicate<S> requirement = node.getRequirement();
        for (int depth = 0; requirement != null && depth < 8; depth++) {
            if (requirement == gamemaster) return true;
            if (requirement instanceof NativeCommandPolicy.Requirement) requirement = ((NativeCommandPolicy.Requirement<S>) requirement).original;
            else if (requirement instanceof NativeHide.Rule) requirement = ((NativeHide.Rule<S>) requirement).original;
            else requirement = (Predicate<S>) wrapped(requirement);
        }
        return false;
    }

    /** The one predicate {@code requirement} keeps in a field, or null when it keeps none or several. */
    static Predicate<?> wrapped(Predicate<?> requirement) {
        for (Class<?> type = requirement.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            Field found = null;
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !Predicate.class.isAssignableFrom(field.getType())) continue;
                if (found != null) return null;
                found = field;
            }
            if (found == null) continue;
            try {
                found.setAccessible(true);
                return (Predicate<?>) found.get(requirement);
            } catch (ReflectiveOperationException | RuntimeException closed) {
                return null;
            }
        }
        return null;
    }

    // -- /checkcommand ------------------------------------------------------------------------------

    static <S, P> int command(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, P target, String raw) {
        String label = raw.trim().toLowerCase(Locale.ROOT);
        while (label.startsWith("/")) label = label.substring(1);
        int space = label.indexOf(' ');
        if (space >= 0) label = label.substring(0, space);
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        CommandNode<S> node = label.isEmpty() ? null : dispatcher.getRoot().getChild(label);
        String canonical = tree == null ? null : tree.canonicalOf(label);
        boolean disabled = tree != null && tree.policy.disabled(label);
        if (node == null && !disabled) {
            say(platform, source, "core.check-command.unknown", "{prefix} &cNo command &f/{command} &cis registered.", "{command}", label);
            return 0;
        }
        String player = target == null ? null : platform.name(target);
        // A disabled Allium command still shows its node until the restart; the game's own one runs as usual.
        boolean may = node != null && target != null && !(disabled && canonical != null) && node.canUse(platform.sourceOf(target));
        if (player == null) {
            say(platform, source, "core.check-command.header", "{prefix} &f/{command}&7:", "{command}", label);
        } else {
            say(platform, source, may ? "core.check-command.may" : "core.check-command.may-not",
                    may ? "{prefix} &f{player} &amay run &f/{command}&a." : "{prefix} &f{player} &cmay not run &f/{command}&c.",
                    "{player}", player, "{command}", label);
        }
        String owner = canonical != null ? "Allium" : node == null ? "Minecraft or another mod" : ownerName(node);
        if (node != null) {
            say(platform, source, "core.check-command.owner", " &8- &7Answered by &f{owner} &7as &f/{name}&7.",
                    "{owner}", owner, "{name}", canonical != null ? canonical : label);
        }
        if (canonical != null) {
            List<String> aliases = new ArrayList<String>();
            for (String alias : tree.labelsOf(canonical)) {
                if (!alias.equals(label) && !alias.startsWith("allium:")) aliases.add(alias);
            }
            if (!aliases.isEmpty()) {
                say(platform, source, "core.check-command.aliases", " &8- &7Aliases: &f{aliases}", "{aliases}", String.join(", ", aliases));
            }
            NativeCommandTree.Permission<S> permission = tree.permissionOf(label);
            if (permission != null) {
                say(platform, source, "core.check-command.permission", " &8- &7Permission: &f{permission}", "{permission}", permission.node);
            } else if (node != null && operatorOnly(platform, node)) {
                say(platform, source, "core.check-command.operator", " &8- &7Operators only; it names no permission.");
            }
        } else if (node != null) {
            say(platform, source, "core.check-command.no-permission",
                    " &8- &7It names no permission; &f{owner} &7may check one when it runs.", "{owner}", owner);
        }
        if (disabled) {
            String name = canonical != null ? canonical : NativeCommandTree.bare(label);
            say(platform, source, "core.check-command.disabled", " &8- &7Allium's &f/{command} &7is off in &fdisabled-commands&7.",
                    "{command}", name);
        } else if (canonical == null && tree != null && dispatcher.getRoot().getChild("allium:" + label) != null) {
            say(platform, source, "core.check-command.taken", " &8- &7Allium also has &f/{command}&7; &f{owner}&7's answers first.",
                    "{command}", label, "{owner}", owner);
            say(platform, source, "core.check-command.namespaced", " &8- &f/allium:{command} &7still runs Allium's.", "{command}", label);
        }
        return may ? 1 : 0;
    }

    /** The mod whose code answers {@code node}: Minecraft, a mod's name, or "Minecraft or another mod" when it cannot tell. */
    static <S> String ownerName(CommandNode<S> node) {
        List<CommandNode<S>> queue = new ArrayList<CommandNode<S>>();
        queue.add(node);
        for (int i = 0; i < queue.size() && i < 64; i++) {
            CommandNode<S> at = queue.get(i);
            if (at.getCommand() != null) {
                NativeMods mods = NativeMods.loaded();
                String id = mods.ownerOf(unwrapCommand(mods, at.getCommand()).getClass());
                if (id.equals("minecraft")) return "Minecraft";
                if (id.equals("allium")) return "Allium";
                NativeMods.Mod mod = id.isEmpty() ? null : mods.byId(id);
                return mod == null ? "Minecraft or another mod" : mod.name;
            }
            // /tell and /xp only redirect to /msg and /experience.
            if (at.getRedirect() != null) queue.add(at.getRedirect());
            queue.addAll(at.getChildren());
        }
        return "Minecraft or another mod";
    }

    /**
     * The command behind Allium's wrappers (the command spy keeps the game's or a mod's in one field),
     * so its owner can be named; Allium's own commands come back as they are.
     */
    static Object unwrapCommand(NativeMods mods, Object command) {
        Object at = command;
        for (int depth = 0; depth < 8 && "allium".equals(mods.ownerOf(at.getClass())); depth++) {
            Field found = null;
            for (Field field : at.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !com.mojang.brigadier.Command.class.isAssignableFrom(field.getType())) continue;
                if (found != null) return at;
                found = field;
            }
            if (found == null) return at;
            try {
                found.setAccessible(true);
                Object inner = found.get(at);
                if (inner == null) return at;
                at = inner;
            } catch (ReflectiveOperationException | RuntimeException closed) {
                return at;
            }
        }
        return at;
    }

    // -- /core status, /core commands, /core dump -----------------------------------------------------

    static final String STATUS = "allium.status";
    static final String DUMP = "allium.dump";
    static final int COMMANDS_PAGE = 40;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);
    private static final DateTimeFormatter HEADER_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT);

    private static String version(NativeMods mods, String id) {
        NativeMods.Mod mod = mods.byId(id);
        return mod == null || mod.version == null ? null : mod.version;
    }

    /** {@code NeoForge 1.21.11}, {@code Fabric 26.1}, or the game version alone when the loader is unknown. */
    static String server(NativeMods mods) {
        String game = version(mods, "minecraft");
        String loader = mods.byId("neoforge") != null ? "NeoForge" : mods.byId("fabricloader") != null ? "Fabric" : "Minecraft";
        return game == null ? loader : loader + " " + game;
    }

    static <S, P> NativeDiagnostics.Facts facts(NativePlatform<S, P> platform, S source) {
        NativeMods mods = NativeMods.loaded();
        String version = version(mods, "allium");
        if (version == null) version = NativeDiagnosticsCommands.class.getPackage().getImplementationVersion();
        List<String> hooks = new ArrayList<String>();
        if (NativePermissions.available()) hooks.add("LuckPerms");
        if (platform.placeholderProvider() != null) hooks.add(platform.placeholderProvider());
        if (mods.byId("economycraft") != null) hooks.add("EconomyCraft");
        NativeServerAccess access = platform.supportsLoginGate() ? NativeAccessCommands.state(platform.dataDirectory(source)) : null;
        NativeUpdates<S, P> updates = platform.updates();
        List<String> worlds = new ArrayList<String>();
        for (String world : platform.worldIds(source)) worlds.add(world);
        long uptime;
        try {
            uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        } catch (RuntimeException | LinkageError unavailable) {
            uptime = 0;
        }
        return new NativeDiagnostics.Facts(version == null ? "?" : version, server(mods), System.getProperty("java.version"), uptime,
                hooks, access == null ? null : access.active(NativeServerAccess.Mode.LOCKDOWN),
                access == null ? null : access.active(NativeServerAccess.Mode.MAINTENANCE),
                updates == null ? null : updates.latestRelease(), updates == null ? null : updates.stagedRelease(),
                platform.onlinePlayers(source).size(), worlds, System.currentTimeMillis());
    }

    static <S, P> int status(NativePlatform<S, P> platform, S source) {
        NativeDiagnostics.Facts facts = facts(platform, source);
        say(platform, source, "core.status.header", "{prefix} &fAllium &dv{version} &7on &f{server}&7, Java &f{java}&7; up &f{uptime}&7.",
                "{version}", facts.version, "{server}", facts.server, "{java}", facts.java,
                "{uptime}", NativePlayerInfo.formatDuration(facts.uptimeMillis));
        say(platform, source, "core.status.storage", " &8- &7Storage: &f{storage}", "{storage}", "files");
        if (!facts.hooks.isEmpty()) {
            say(platform, source, "core.status.hooks", " &8- &7Working with: &f{plugins}", "{plugins}", String.join(", ", facts.hooks));
        }
        if (facts.lockdown != null) {
            say(platform, source, "core.status.lockdown", " &8- &cLockdown has been on for &f{duration}&c, turned on by &f{by}&c.",
                    "{duration}", NativePlayerInfo.formatDuration(facts.now - facts.lockdown.since), "{by}", facts.lockdown.by);
        }
        if (facts.maintenance != null) {
            say(platform, source, "core.status.maintenance", " &8- &cMaintenance has been on for &f{duration}&c, turned on by &f{by}&c.",
                    "{duration}", NativePlayerInfo.formatDuration(facts.now - facts.maintenance.since), "{by}", facts.maintenance.by);
        }
        if (facts.staged != null) {
            say(platform, source, "core.status.update-staged", " &8- &7Allium &f{release} &7is downloaded and installs on the next restart.",
                    "{release}", facts.staged);
        } else if (facts.update != null) {
            clickable(platform, source, NativeMessages.text(platform, source, "core.status.update",
                    " &8- &eAllium &f{release} &eis out: <click:run_command:/allium update><hover:show_text:'&7Click to see it.'>&b/allium update</hover></click>",
                    "{release}", facts.update));
        }
        say(platform, source, "core.status.players", " &8- &7Players online: &f{count}&7; worlds: &f{worlds}",
                "{count}", String.valueOf(facts.players), "{worlds}", String.join(", ", facts.worlds));
        return 1;
    }

    /** Labels of Allium's that the game or another mod answers, as {@code /label (Owner)}. */
    static <S> List<String> taken(CommandDispatcher<S> dispatcher, NativeCommandTree<S> tree) {
        List<String> out = new ArrayList<String>();
        for (String label : tree.takenLabels().keySet()) {
            CommandNode<S> node = dispatcher.getRoot().getChild(label);
            if (node == null || tree.canonicalOf(label) != null) continue;
            String owner = ownerName(node);
            if (!owner.equals("Allium")) out.add("/" + label + " (" + owner + ")");
        }
        return out;
    }

    static <S, P> int commands(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, int page) {
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        if (tree == null) return 0;
        List<String> names = new ArrayList<String>(tree.canonicalNames());
        Collections.sort(names);
        int pages = Math.max(1, (names.size() + COMMANDS_PAGE - 1) / COMMANDS_PAGE);
        int shown = Math.min(Math.max(1, page), pages);
        say(platform, source, "core.commands.native-header", "{prefix} &f{count} &7Allium commands answer here. Click one to fill it in.",
                "{count}", String.valueOf(names.size()));
        NativeText line = NativeText.of("§7");
        List<String> slice = names.subList((shown - 1) * COMMANDS_PAGE, Math.min(shown * COMMANDS_PAGE, names.size()));
        for (int i = 0; i < slice.size(); i++) {
            String canonical = slice.get(i);
            String label = label(tree, canonical);
            if (i > 0) line.append("§7, ");
            NativeCommandTree.Permission<S> permission = tree.permissionOf(label);
            CommandNode<S> node = dispatcher.getRoot().getChild(label);
            String needs = permission != null ? permission.node : node != null && operatorOnly(platform, node) ? "operators only" : "none named";
            appendAuthored(line, NativeMessages.text(platform, source, "core.commands.entry",
                    "<click:suggest_command:/{command} ><hover:show_text:'&f{usage}\\n&7Permission: &f{permission}'>&f/{command}</hover></click>",
                    "{command}", label, "{usage}", "/" + label, "{permission}", needs));
        }
        NativeMessages.line(platform, source, line);
        if (pages > 1) NativeHelpCommands.footer(platform, source, shown, pages, "/allium commands ");
        List<String> disabled = tree.policy.disabledFamilies();
        if (!disabled.isEmpty()) {
            List<String> slashed = new ArrayList<String>();
            for (String name : disabled) slashed.add("/" + name);
            say(platform, source, "core.commands.disabled", "&7Off in disabled-commands: &f{commands}", "{commands}", String.join(", ", slashed));
        }
        List<String> taken = taken(dispatcher, tree);
        if (!taken.isEmpty()) {
            say(platform, source, "core.commands.taken", "&7Another plugin answers: &f{commands}", "{commands}", String.join(", ", taken));
        }
        return names.size();
    }

    /** The label that runs {@code canonical}: its own name when Allium holds it, else its {@code allium:} form. */
    private static <S> String label(NativeCommandTree<S> tree, String canonical) {
        List<String> labels = tree.labelsOf(canonical);
        if (labels.contains(canonical)) return canonical;
        for (String each : labels) if (!each.contains(":")) return each;
        return "allium:" + canonical;
    }

    /** The text of {@code /core dump}. */
    static <S, P> String dumpText(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, ZonedDateTime now) {
        Path data = platform.dataDirectory(source);
        NativeMods mods = NativeMods.loaded();
        StringBuilder out = new StringBuilder();
        out.append("# Allium dump, ").append(HEADER_TIME.format(now)).append('\n');
        out.append("# Passwords, tokens, webhook links, hosts and IP addresses are shown as ").append(NativeDiagnostics.HIDDEN)
                .append(". Read it before you share it.\n");
        section(out, "Status");
        for (String line : NativeDiagnostics.plain(facts(platform, source))) out.append(line).append('\n');
        String loader = mods.byId("neoforge") != null ? "NeoForge " + version(mods, "neoforge")
                : mods.byId("fabricloader") != null ? "Fabric Loader " + version(mods, "fabricloader") : "unknown";
        out.append("Loader: ").append(loader).append('\n');
        out.append("Java: ").append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vendor"))
                .append("), ").append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.arch")).append('\n');
        Runtime runtime = Runtime.getRuntime();
        out.append("Memory: ").append((runtime.totalMemory() - runtime.freeMemory()) / 1_048_576).append(" MB used of ")
                .append(runtime.maxMemory() / 1_048_576).append(" MB\n");

        section(out, "Commands");
        NativeCommandTree<S> tree = NativeCommandTree.of(dispatcher);
        if (tree != null) {
            out.append("Allium commands: ").append(tree.canonicalNames().size()).append('\n');
            List<String> disabled = new ArrayList<String>();
            for (String name : tree.policy.disabledFamilies()) disabled.add("/" + name);
            out.append("Off in disabled-commands: ").append(disabled.isEmpty() ? "none" : String.join(", ", disabled)).append('\n');
            List<String> taken = taken(dispatcher, tree);
            out.append("Answered by the game or another mod: ").append(taken.isEmpty() ? "none" : String.join(", ", taken)).append('\n');
        }

        List<NativeMods.Mod> installed = new ArrayList<NativeMods.Mod>(mods.installed());
        Collections.sort(installed, (a, b) -> String.valueOf(a.name).compareToIgnoreCase(String.valueOf(b.name)));
        section(out, "Mods (" + installed.size() + ")");
        for (NativeMods.Mod mod : installed) out.append(mod.name).append(' ').append(mod.version).append(" (").append(mod.id).append(")\n");

        for (String file : NativeDiagnostics.configFiles(data)) {
            section(out, file);
            out.append(NativeDiagnostics.redactedFile(data.resolve(file)));
        }
        section(out, "Files in plugins/" + data.getFileName());
        for (String line : NativeDiagnostics.folderListing(data)) out.append(line).append('\n');
        return out.toString();
    }

    private static void section(StringBuilder out, String title) {
        out.append("\n== ").append(title).append(" ==\n");
    }

    /** Writes {@code plugins/Allium/dumps/dump-<time>.txt} and returns it. */
    static <S, P> Path writeDump(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source, ZonedDateTime now) throws IOException {
        Path folder = platform.dataDirectory(source).resolve(NativeDiagnostics.FOLDER);
        Files.createDirectories(folder);
        Path file = folder.resolve("dump-" + FILE_TIME.format(now) + ".txt");
        Files.write(file, dumpText(dispatcher, platform, source, now).getBytes(StandardCharsets.UTF_8));
        return file;
    }

    static <S, P> int dump(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, S source) {
        try {
            Path file = writeDump(dispatcher, platform, source, ZonedDateTime.now());
            Path plugins = platform.dataDirectory(source).toAbsolutePath().getParent();
            Path root = plugins == null ? null : plugins.getParent();
            String shown = (root == null ? file.toString() : root.relativize(file.toAbsolutePath()).toString()).replace('\\', '/');
            P actor = platform.playerOrNull(source);
            System.out.println("[Allium] " + (actor == null ? "Console" : platform.name(actor)) + " wrote a dump to " + shown + ".");
            say(platform, source, "core.dump.written",
                    "{prefix} &aWrote &f{file}&a. Passwords, tokens, webhook links, hosts and IP addresses in it are hidden; read it before you share it.",
                    "{file}", shown);
            return 1;
        } catch (IOException | RuntimeException failed) {
            System.err.println("[Allium] Could not write the dump: " + failed);
            say(platform, source, "core.dump.failed", "{prefix} &cCould not write the dump (&f{error}&c). The console has more.",
                    "{error}", failed.getClass().getSimpleName());
            return 0;
        }
    }

    // -- /checkplaceholder --------------------------------------------------------------------------

    static <S, P> int list(NativePlatform<S, P> platform, S source) {
        if (platform.placeholderProvider() == null) {
            say(platform, source, "core.placeholder.list-no-provider",
                    "{prefix} &7Text Placeholder API is not installed, so placeholders stay as written.");
            return 0;
        }
        // Passed as values: the template itself goes through the placeholder API.
        say(platform, source, "core.placeholder.list-native",
                "{prefix} &f{provider} &7fills &f{format}&7, such as &f{examples}&7. Allium adds &f{nickname}&7.",
                "{provider}", platform.placeholderProvider(), "{format}", "%namespace:name%",
                "{examples}", "%player:name%, %server:tps%", "{nickname}", "%allium:nickname%");
        return 1;
    }

    /** {@code player:name} alone means {@code %player:name%}. */
    static String input(String text) {
        String trimmed = text.trim();
        return trimmed.indexOf('%') < 0 && trimmed.indexOf(' ') < 0 ? "%" + trimmed + "%" : trimmed;
    }

    static <S, P> int placeholder(NativePlatform<S, P> platform, S source, P target, String text) {
        String input = input(text);
        String result = platform.expandPlaceholders(platform.sourceOf(target), input);
        if (result == null) result = "";
        say(platform, source, "core.placeholder.result", "{prefix} &7{text} &8for &f{player}&8: &f{result}",
                "{text}", input, "{player}", platform.name(target), "{result}", result);
        if (CODES.matcher(result).find()) {
            say(platform, source, "core.placeholder.raw", " &8- &7With its codes: &f{raw}", "{raw}", result.replace('§', '&'));
        }
        if (result.equals(input)) {
            if (platform.placeholderProvider() == null) {
                say(platform, source, "core.placeholder.no-provider",
                        " &8- &eNothing was filled. Text Placeholder API is not installed, so placeholders stay as written.");
            } else {
                say(platform, source, "core.placeholder.unchanged", " &8- &eNothing was filled: no installed placeholder matched.");
            }
        }
        return 1;
    }
}
