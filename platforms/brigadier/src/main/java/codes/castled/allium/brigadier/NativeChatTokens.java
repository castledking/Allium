package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeEconomyBackend;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeYaml;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses the writer's text once, before channel formatting. Inserted names and labels are never parsed as tokens. */
final class NativeChatTokens {
    private static final String MARKER = "\u0000ALLIUM_TOKEN\u0000";
    private static final Pattern PLACEHOLDER = Pattern.compile("%([a-zA-Z0-9_:-]+)%");
    private static final DateTimeFormatter SERVER_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss zzz", Locale.ROOT);
    private static final Map<NativeYaml, NativeChatTokens> CACHE = new WeakHashMap<>();
    private final Map<String, Rule> matches = new LinkedHashMap<>();
    private final Map<String, Rule> commands = new LinkedHashMap<>();
    private final Pattern pattern;

    static synchronized NativeChatTokens of(NativeConfig config) {
        return CACHE.computeIfAbsent(config.raw(), NativeChatTokens::new);
    }

    private static final class Rule {
        final String name, permission, text, hover;
        final boolean everyone;

        Rule(String name, String permission, String text, String hover, boolean everyone) {
            this.name = name;
            this.permission = permission;
            this.text = text;
            this.hover = hover;
            this.everyone = everyone;
        }

        boolean allowed(UUID player, boolean op) {
            return NativePermissions.has(player, permission, everyone || op);
        }
    }

    private static final class Capture {
        final List<ChatShare> shares = new ArrayList<>();
        boolean checkedHands;
        boolean handsBlocked;
    }

    private NativeChatTokens(NativeYaml yaml) {
        if (yaml.getBoolean("modules.chat", true)) {
            if (yaml.getBoolean("chat.item.enabled", true)) {
                share(yaml, "item", "item", "item.tokens", "i", "hand");
                share(yaml, "offhand", "offhand", "item.offhand-tokens", "off");
            }
            if (yaml.getBoolean("chat.inventory.enabled", true)) {
                share(yaml, "inv", "inventory", "inventory.inventory-tokens", "inventory");
                share(yaml, "ender", "enderchest", "inventory.ender-tokens", "enderchest", "ec", "e");
                share(yaml, "armor", "armor", "inventory.armor-tokens", "armour");
            }
            text(yaml, "ping", "&7[&f%allium_ping%ms&7]");
            text(yaml, "pos", "&7[&f%allium_x%, %allium_y%, %allium_z%&7]", "loc");
            text(yaml, "money", "&7[&f%allium_balance_display%&7]", "bal", "m");
            text(yaml, "playtime", "&7[&f%allium_playtime_short%&7]");
            text(yaml, "gametime", "&7[&f%allium_world_time_24%&7]");
            text(yaml, "time", "&7[&f%allium_server_time%&7]");
            NativeYaml.Section chat = yaml.root().section("chat");
            NativeYaml.Section tokens = chat == null ? null : chat.section("tokens");
            if (tokens != null) for (String name : tokens.keys()) {
                if (name.matches("[A-Za-z0-9_-]{1,32}") && !canonical(name.toLowerCase(Locale.ROOT))) {
                    text(yaml, name, "");
                }
            }
        }
        List<String> words = new ArrayList<>(matches.keySet());
        words.sort((a, b) -> Integer.compare(b.length(), a.length()));
        words.replaceAll(Pattern::quote);
        pattern = words.isEmpty() ? null : Pattern.compile(String.join("|", words), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private void share(NativeYaml yaml, String name, String permission, String path, String... aliases) {
        add(yaml, new Rule(name, "allium.chat." + permission, null, null, true), "chat." + path, aliases);
    }

    private void text(NativeYaml yaml, String key, String fallback, String... aliases) {
        String path = "chat.tokens." + key + ".";
        String text = yaml.getString(path + "text", fallback);
        if (!yaml.getBoolean(path + "enabled", true) || text.trim().isEmpty()) return;
        String name = key.toLowerCase(Locale.ROOT);
        String hover = yaml.getString(path + "hover", String.join("\n", yaml.getStringList(path + "hover")));
        add(yaml, new Rule(name, "allium.chat.token." + name, text, hover, !fallback.isEmpty()), path + "match", aliases);
    }

    private boolean canonical(String name) {
        Rule rule = commands.get(name);
        return rule != null && rule.name.equals(name);
    }

    private void add(NativeYaml yaml, Rule rule, String path, String... aliases) {
        List<String> written = new ArrayList<>();
        if (yaml.contains(path)) {
            String single = yaml.getString(path, null);
            if (single == null) written.addAll(yaml.getStringList(path));
            else written.add(single);
        } else {
            written.add("[" + rule.name + "]");
            for (String alias : aliases) written.add("[" + alias + "]");
        }
        // Configurations shipped before hand, e and m had exactly the older default lists.
        if (written.equals(Arrays.asList("[item]", "[i]"))) written.add("[hand]");
        if (written.equals(Arrays.asList("[ender]", "[enderchest]", "[ec]"))) written.add("[e]");
        if (written.equals(Arrays.asList("[money]", "[bal]"))) written.add("[m]");
        for (String value : written) {
            String token = value.trim().toLowerCase(Locale.ROOT);
            if (!token.matches("[^@\\s\\p{Cntrl}]{1,32}")) continue;
            // Command names outrank aliases, even if the player lacks permission for the named type.
            if (!canonical(rule.name)) commands.put(rule.name, rule);
            if (matches.putIfAbsent(token, rule) != null) continue;
            if (token.matches("\\[[a-z0-9_-]+\\]")) commands.putIfAbsent(token.substring(1, token.length() - 1), rule);
        }
    }

    List<String> suggestions(UUID player, boolean op) {
        List<String> types = new ArrayList<>();
        for (Map.Entry<String, Rule> entry : commands.entrySet()) {
            if (entry.getValue().allowed(player, op)) types.add(entry.getKey());
        }
        return types;
    }

    boolean canShare(UUID player, boolean op, String type) {
        Rule rule = commands.get(type);
        return rule != null && rule.name.equals(type) && rule.text == null && rule.allowed(player, op);
    }

    /** A rendered message has rich pieces for recipients and a separate plain body for relays. */
    static final class Body {
        final String marked;
        final List<NativeText> pieces;
        final List<ChatShare> shares;

        Body(String marked, List<NativeText> pieces, List<ChatShare> shares) {
            this.marked = marked;
            this.pieces = pieces;
            this.shares = shares;
        }

        boolean changed() { return !pieces.isEmpty(); }

        NativeText render(String formatted) {
            if (!changed()) return NativeText.of(formatted);
            NativeText out = new NativeText();
            int start = 0, i = 0, next;
            String color = "";
            while ((next = formatted.indexOf(MARKER, start)) >= 0) {
                String before = color + formatted.substring(start, next);
                if (!before.isEmpty()) out.append(before);
                for (int pos = before.length() - 2; pos >= 0; pos--) {
                    if (before.charAt(pos) == '§' && "0123456789abcdefr".indexOf(before.charAt(pos + 1)) >= 0) {
                        color = before.substring(pos, pos + 2);
                        break;
                    }
                }
                for (NativeText.Part part : pieces.get(i++ % pieces.size()).parts()) {
                    out.append(part.text, null, false, part.hover);
                }
                start = next + MARKER.length();
            }
            if (start < formatted.length()) out.append(color + formatted.substring(start));
            return out;
        }

        String plain() {
            if (!changed()) return NativePlayerInfo.stripColorCodes(marked);
            StringBuilder out = new StringBuilder();
            int start = 0;
            for (NativeText piece : pieces) {
                int next = marked.indexOf(MARKER, start);
                // The first part is the label. Additional inventory pages are hover controls only.
                out.append(marked, start, next).append(piece.parts().get(0).text);
                start = next + MARKER.length();
            }
            return NativePlayerInfo.stripColorCodes(out.append(marked, start, marked.length()).toString());
        }
    }

    /** Direct requests are /chatshow arguments. A rejected request never broadcasts the raw argument. */
    <S, P> Body expand(NativePlatform<S, P> platform, S source, P sender, NativePlayerInfo.SessionState sessions,
                       String raw, boolean direct) {
        if (sender == null || (pattern == null && !direct)) {
            return new Body(raw, Collections.emptyList(), Collections.emptyList());
        }
        UUID id = platform.id(sender);
        boolean op = platform.isGamemasterPlayer(sender);
        Capture capture = new Capture();
        if (direct) {
            Rule rule = commands.get(raw.toLowerCase(Locale.ROOT));
            if (rule == null || !rule.allowed(id, op)) {
                unavailable(platform, source);
                return null;
            }
            NativeText text = label(rule, platform, source, sender, sessions, capture, true);
            return text == null ? null : new Body(MARKER, Collections.singletonList(text), capture.shares);
        }
        String input = raw.replace("\u0000", "");
        Matcher found = pattern.matcher(input);
        Set<Rule> used = new HashSet<>();
        StringBuilder out = new StringBuilder();
        List<NativeText> pieces = new ArrayList<>();
        int start = 0;
        while (found.find()) {
            Rule rule = matches.get(found.group().toLowerCase(Locale.ROOT));
            if (rule == null || !used.add(rule) || !rule.allowed(id, op)) continue;
            NativeText text = label(rule, platform, source, sender, sessions, capture, false);
            if (text == null) continue;
            out.append(input, start, found.start()).append(MARKER);
            pieces.add(text);
            start = found.end();
        }
        return new Body(out.append(input, start, input.length()).toString(), pieces, capture.shares);
    }

    private static <S, P> void unavailable(NativePlatform<S, P> platform, S source) {
        NativeMessages.say(platform, source, "chat.share-unavailable", "{prefix} &cNothing to share for that type. Use Tab after &f/chatshow &cto see your options.");
    }

    private <S, P> NativeText label(Rule rule, NativePlatform<S, P> platform, S source, P player,
                                    NativePlayerInfo.SessionState sessions, Capture capture, boolean direct) {
        NativeConfig config = platform.config(source);
        if (rule.text != null) {
            String text = fill(platform, source, player, sessions, rule.text);
            if (text == null || text.trim().isEmpty()) {
                if (direct) unavailable(platform, source);
                return null;
            }
            String hover = fill(platform, source, player, sessions, rule.hover);
            return new NativeText().append(cut(text.replace('\n', ' '), 100), null, false,
                    hover == null || hover.isEmpty() ? null : cut(hover, 1000));
        }
        boolean hand = rule.name.equals("item") || rule.name.equals("offhand");
        if (hand && capture.handsBlocked) return null;
        ChatShare share = platform.chatShare(player, rule.name);
        if (share == null) {
            if (direct) unavailable(platform, source);
            return null;
        }
        if (hand) {
            if (share.items.isEmpty()) {
                if (direct) unavailable(platform, source);
                return null;
            }
            long cooldown = itemCooldown(config.raw());
            if (!capture.checkedHands && cooldown > 0 && sessions != null && !NativePermissions.hasExplicit(platform.id(player),
                    "allium.chat.item.bypass", platform.isGamemasterPlayer(player))) {
                capture.checkedHands = true;
                long left = sessions.showItem(platform.id(player), cooldown);
                if (left > 0) {
                    capture.handsBlocked = true;
                    NativeMessages.say(platform, source, direct ? "chat.share-cooldown" : "chat.item-cooldown",
                            "{prefix} &eYou can show an item again in {time}s.",
                            "{time}", Long.toString((left + 999L) / 1000L));
                    return null;
                }
            }
        }
        capture.shares.add(share);
        return NativeShareText.render(share, config.raw());
    }

    private static long itemCooldown(NativeYaml config) {
        try {
            double seconds = Double.parseDouble(config.getString("chat.item.cooldown-seconds", "0"));
            return Math.round(Math.max(0, Math.min(seconds, 3600)) * 1000);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    static String cut(String text, int max) {
        return text.codePointCount(0, text.length()) > max ? text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…" : text;
    }

    /** Only administrator-authored text reaches the placeholder integration. */
    private static <S, P> String fill(NativePlatform<S, P> platform, S source, P player,
                                      NativePlayerInfo.SessionState sessions, String template) {
        if (template.isEmpty()) return "";
        Matcher matcher = PLACEHOLDER.matcher(platform.expandPlaceholders(source, template));
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            String value;
            switch (key) {
                case "player_name": case "allium_name": value = platform.name(player); break;
                case "player_gamemode": value = platform.gameMode(player); break;
                case "allium_ping": value = Integer.toString(Math.max(0, platform.ping(player))); break;
                case "allium_x": case "allium_y": case "allium_z": case "allium_world":
                    Homes.Position pos = platform.positionOf(player);
                    value = key.equals("allium_world") ? pos.world : Integer.toString((int) Math.floor(
                            key.equals("allium_x") ? pos.x : key.equals("allium_y") ? pos.y : pos.z));
                    break;
                case "allium_balance": case "allium_balance_display":
                    if (!platform.config(source).isModuleEnabled("economy")) return null;
                    NativeEconomyBackend economy = platform.economyBackend(source);
                    BigDecimal amount = economy.balance(platform.id(player));
                    if (amount == null) return null;
                    value = key.equals("allium_balance") ? amount.stripTrailingZeros().toPlainString() : economy.formatMoney(amount);
                    break;
                case "allium_playtime": case "allium_playtime_short":
                    long millis = new NativePlayerInfo(platform.dataDirectory(source)).savedPlaytimeMillis(platform.id(player));
                    if (sessions != null) millis += sessions.currentSessionMillis(platform.id(player));
                    value = NativePlayerInfo.formatDuration(millis);
                    if (key.equals("allium_playtime_short")) {
                        String[] parts = value.split(" ", 3);
                        if (parts.length == 3) value = parts[0] + " " + parts[1];
                    }
                    break;
                case "allium_world_time_24": case "allium_world_time_24h":
                    Long ticks = platform.worldDayTime(player);
                    if (ticks == null) return null;
                    value = String.format(Locale.ROOT, "%02d:%02d", (Math.floorMod(ticks, 24000L) / 1000L + 6) % 24,
                            Math.floorMod(ticks, 1000L) * 60L / 1000L);
                    break;
                case "allium_server_time": value = SERVER_TIME.format(ZonedDateTime.now()); break;
                default: return null;
            }
            if (value == null || value.trim().isEmpty()) return null;
            matcher.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return NativeConfig.formatColors(matcher.appendTail(result).toString());
    }
}
