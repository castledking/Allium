package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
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
    private static final Pattern CLICK = Pattern.compile(
            "<click:(suggest_command|run_command):([^>]*)>(?:<hover:show_text:'([^']*)'>)?(.*?)(?:</hover>)?</click>");
    private static final Pattern TAGS = Pattern.compile("</?(?:click|hover)(?::[^>]*)?>");

    private NativeDiagnosticsCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        registerOne(dispatcher, platform, onlinePlayers, "checkperm", PERM, "/checkperm [player] <permission>");
        registerOne(dispatcher, platform, onlinePlayers, "checkcommand", PERM, "/checkcommand [player] <command>");
        registerOne(dispatcher, platform, onlinePlayers, "checkplaceholder", PLACEHOLDER, "/checkplaceholder [player] <text>");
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

    /**
     * Sends a line authored with one {@code <click:suggest_command:...>} (or {@code run_command})
     * span, optionally wrapping {@code <hover:show_text:'...'>}, as clickable text; other tags are dropped.
     */
    static <S, P> void clickable(NativePlatform<S, P> platform, S source, String authored) {
        Matcher click = CLICK.matcher(authored);
        if (!click.find()) {
            NativeMessages.line(platform, source, TAGS.matcher(authored).replaceAll(""));
            return;
        }
        String hover = click.group(3) == null ? null : TAGS.matcher(click.group(3)).replaceAll("");
        NativeText line = NativeText.of(TAGS.matcher(authored.substring(0, click.start())).replaceAll(""));
        line.append(TAGS.matcher(click.group(4)).replaceAll(""), click.group(2), click.group(1).equals("run_command"), hover);
        line.append(TAGS.matcher(authored.substring(click.end())).replaceAll(""));
        NativeMessages.line(platform, source, line);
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
        String owner = canonical != null ? "Allium" : "Minecraft or another mod";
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
