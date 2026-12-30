package codes.castled.allium.chat;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.text.FormattedText;
import codes.castled.allium.text.TextFormatter;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.TranslatableComponent;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The text {@code [item]} becomes in chat and the tooltip shown over it. Bukkit's chat components
 * cannot carry 1.20.5+ item components, so the tooltip is built from the item: its name,
 * enchantments, durability and lore. Item and enchantment names are translated by the client.
 */
final class ChatItems {

    private ChatItems() {
    }

    record Held(ItemStack stack, int slot) {}

    /** The usual item token falls back to the off hand. An explicit offhand token never reads the main hand. */
    static @Nullable Held held(Player player, boolean offhand) {
        var inventory = player.getInventory();
        if (!offhand) {
            ItemStack main = inventory.getItemInMainHand();
            if (main != null && !main.getType().isAir() && main.getAmount() > 0) return new Held(main, inventory.getHeldItemSlot());
        }
        ItemStack off = inventory.getItemInOffHand();
        return off != null && !off.getType().isAir() && off.getAmount() > 0 ? new Held(off, 40) : null;
    }

    /** Convert only the visible summary on the owner's thread. Nothing here retains the Bukkit stack. */
    static ChatShare.Item preview(int slot, ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        String display = meta != null && meta.hasDisplayName() ? meta.getDisplayName() : null;
        String name = display == null || stripped(display).isBlank() ? typeName(item.getType())
                : cut(legacy(display), 128).toPlainText();
        int damage = meta instanceof Damageable worn ? Math.max(0, worn.getDamage()) : 0;
        boolean glint = !item.getEnchantments().isEmpty() || item.getType() == Material.ENCHANTED_GOLDEN_APPLE
                || meta instanceof EnchantmentStorageMeta book && book.hasStoredEnchants();
        return new ChatShare.Item(slot, item.getType().getKey().toString(), name, item.getAmount(),
                damage, Math.max(0, item.getType().getMaxDurability()), glint);
    }

    static ChatShare preview(ChatSnapshots.Shared copy) {
        var items = new ArrayList<ChatShare.Item>();
        for (int slot = 0; slot < copy.items().length; slot++) {
            ItemStack item = copy.items()[slot];
            if (item != null) items.add(preview(slot, item));
        }
        return new ChatShare(copy.ownerName(), copy.kind().type, items);
    }

    /**
     * {@code chat.item.format} with {@code {item}} and {@code {amount}}. The format is trusted; the
     * item's name is not, so its own § colours are kept but nothing in it is read as formatting.
     */
    static FormattedText label(ItemStack item, ChatItemSettings rules) {
        // The whole format is parsed at once so a colour carries past {item}; the name then takes the marker's place.
        String format = rules.format().replace("{amount}", item.getAmount() > 1 ? " x" + item.getAmount() : "")
                .replace(String.valueOf(NAME_MARKER), "").replace("{item}", String.valueOf(NAME_MARKER));
        FormattedText name = name(item, rules.maxNameLength());
        List<FormattedText.StyledGlyph> glyphs = new ArrayList<>();
        for (var around : TextFormatter.parse(format).glyphs()) {
            if (around.codePoint() != NAME_MARKER) {
                glyphs.add(around);
                continue;
            }
            for (var glyph : name.glyphs()) {
                boolean own = glyph.rgb() != -1 || glyph.legacyColorChar() != '\0';
                glyphs.add(own ? glyph : new FormattedText.StyledGlyph(glyph.codePoint(), around.rgb(), around.legacyColorChar(),
                        glyph.decorations() != 0 ? glyph.decorations() : around.decorations()));
            }
        }
        return new FormattedText(glyphs);
    }

    /** Stands for {item} while the format is parsed; a format cannot contain it. */
    private static final char NAME_MARKER = '\uF8FF';

    /** The item's custom name with its own colours, or its type's name, cut to {@code max} characters. */
    static FormattedText name(ItemStack item, int max) {
        ItemMeta meta = item.getItemMeta();
        String custom = meta != null && meta.hasDisplayName() ? meta.getDisplayName() : null;
        FormattedText name = custom == null || stripped(custom).isBlank()
                ? new FormattedText(plain(typeName(item.getType()))) : legacy(custom);
        return cut(name, max);
    }

    /** {@code text} cut to {@code max} glyphs, the last one an ellipsis in the style it replaces. */
    static FormattedText cut(FormattedText text, int max) {
        if (text.length() <= max) return text;
        var cut = new ArrayList<>(text.glyphs().subList(0, Math.max(0, max - 1)));
        var last = text.glyphs().get(cut.size());
        cut.add(new FormattedText.StyledGlyph('…', last.rgb(), last.legacyColorChar(), last.decorations()));
        return new FormattedText(cut);
    }

    /** {@code DIAMOND_SWORD} as {@code Diamond Sword}, for chat text, Discord and the console. */
    static String typeName(Material type) {
        StringBuilder out = new StringBuilder();
        for (String word : type.name().toLowerCase(Locale.ROOT).split("_")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word, 1, word.length());
        }
        return out.toString();
    }

    /** The tooltip: name, enchantments, unbreakable, durability and lore, as the client would list them. */
    static BaseComponent[] tooltip(ItemStack item) {
        ItemMeta meta = item.getItemMeta();
        List<BaseComponent> lines = new ArrayList<>();
        boolean enchanted = !item.getEnchantments().isEmpty();
        if (meta != null && meta.hasDisplayName() && !stripped(meta.getDisplayName()).isBlank()) {
            TextComponent name = new TextComponent(TextComponent.fromLegacyText(clean(meta.getDisplayName())));
            name.setItalic(true);
            if (enchanted) name.setColor(ChatColor.AQUA);
            lines.add(name);
        } else {
            BaseComponent name = typeComponent(item.getType());
            name.setColor(enchanted ? ChatColor.AQUA : ChatColor.WHITE);
            lines.add(name);
        }
        if (meta != null) {
            if (!hidden(meta, "HIDE_ENCHANTS")) {
                enchantments(meta.getEnchants(), lines);
            }
            if (meta instanceof EnchantmentStorageMeta book && !hidden(meta, "HIDE_POTION_EFFECTS") && !hidden(meta, "HIDE_ADDITIONAL_TOOLTIP")
                    && !hidden(meta, "HIDE_STORED_ENCHANTS")) {
                enchantments(book.getStoredEnchants(), lines);
            }
            if (meta.isUnbreakable() && !hidden(meta, "HIDE_UNBREAKABLE")) {
                TranslatableComponent unbreakable = new TranslatableComponent("item.unbreakable");
                unbreakable.setColor(ChatColor.BLUE);
                lines.add(unbreakable);
            }
            int max = item.getType().getMaxDurability();
            if (max > 0 && !meta.isUnbreakable() && meta instanceof Damageable damageable && damageable.hasDamage()) {
                TranslatableComponent durability = new TranslatableComponent("item.durability",
                        Integer.toString(Math.max(0, max - damageable.getDamage())), Integer.toString(max));
                durability.setColor(ChatColor.GRAY);
                lines.add(durability);
            }
            if (meta.hasLore() && meta.getLore() != null) {
                for (String line : meta.getLore()) {
                    TextComponent lore = new TextComponent(TextComponent.fromLegacyText(clean(line)));
                    lore.setColor(ChatColor.DARK_PURPLE);
                    lore.setItalic(true);
                    lines.add(lore);
                }
            }
        }
        List<BaseComponent> joined = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) joined.add(new TextComponent("\n"));
            joined.add(lines.get(i));
        }
        return joined.toArray(BaseComponent[]::new);
    }

    private static void enchantments(Map<Enchantment, Integer> enchantments, List<BaseComponent> lines) {
        enchantments.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().getKey().toString()))
                .forEach(entry -> {
                    var key = entry.getKey().getKey();
                    TranslatableComponent line = new TranslatableComponent("enchantment." + key.getNamespace() + "." + key.getKey());
                    line.setColor(key.getKey().endsWith("_curse") ? ChatColor.RED : ChatColor.GRAY);
                    int level = entry.getValue();
                    if (level != 1 || entry.getKey().getMaxLevel() != 1) {
                        line.addExtra(" ");
                        line.addExtra(level >= 1 && level <= 10 ? new TranslatableComponent("enchantment.level." + level)
                                : new TextComponent(Integer.toString(level)));
                    }
                    lines.add(line);
                });
    }

    /** The client's own name for the item type, or a readable fallback where the server cannot say. */
    private static BaseComponent typeComponent(Material type) {
        try {
            return new TranslatableComponent(type.getItemTranslationKey());
        } catch (LinkageError | RuntimeException unavailable) {
            return new TextComponent(typeName(type));
        }
    }

    /** By name, so flags that newer servers renamed or removed are just not set. */
    private static boolean hidden(ItemMeta meta, String flag) {
        for (ItemFlag set : meta.getItemFlags()) if (set.name().equals(flag)) return true;
        return false;
    }

    /** One line: no line breaks or control characters. */
    static String clean(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> {
            if (!Character.isISOControl(cp) && !(cp >= 0xE000 && cp <= 0xE003)) out.appendCodePoint(cp);
        });
        return out.toString();
    }

    private static String stripped(String legacy) {
        return clean(legacy).replaceAll("(?i)§[0-9a-fk-orx]", "");
    }

    private static List<FormattedText.StyledGlyph> plain(String text) {
        List<FormattedText.StyledGlyph> glyphs = new ArrayList<>();
        text.codePoints().forEach(cp -> glyphs.add(new FormattedText.StyledGlyph(cp, -1, '\0', (byte) 0)));
        return glyphs;
    }

    /** § colours and styles only: {@code &} and {@code <} stay as written. */
    static FormattedText legacy(String text) {
        String clean = clean(text);
        List<FormattedText.StyledGlyph> glyphs = new ArrayList<>();
        int rgb = -1;
        char color = '\0';
        byte decorations = 0;
        for (int i = 0; i < clean.length(); ) {
            int cp = clean.codePointAt(i);
            if (cp == '§' && i + 1 < clean.length()) {
                char code = Character.toLowerCase(clean.charAt(i + 1));
                if (code == 'x' && i + 14 <= clean.length()) {
                    int hex = hex(clean, i + 2);
                    if (hex != -1) {
                        rgb = hex;
                        color = '\0';
                        decorations = 0;
                        i += 14;
                        continue;
                    }
                }
                int index = TextFormatter.legacyColorIndex(code);
                if (index != -1) {
                    color = code;
                    rgb = -1;
                    decorations = 0;
                } else if (code == 'r') {
                    color = '\0';
                    rgb = -1;
                    decorations = 0;
                } else {
                    decorations |= switch (code) {
                        case 'k' -> FormattedText.DEC_OBFUSCATED;
                        case 'l' -> FormattedText.DEC_BOLD;
                        case 'm' -> FormattedText.DEC_STRIKETHROUGH;
                        case 'n' -> FormattedText.DEC_UNDERLINED;
                        case 'o' -> FormattedText.DEC_ITALIC;
                        default -> 0;
                    };
                }
                i += 2;
                continue;
            }
            glyphs.add(new FormattedText.StyledGlyph(cp, rgb, color, decorations));
            i += Character.charCount(cp);
        }
        return new FormattedText(glyphs);
    }

    /** §x§R§R§G§G§B§B after the {@code §x}, or -1. */
    private static int hex(String text, int from) {
        int value = 0;
        for (int i = 0; i < 6; i++) {
            int at = from + i * 2;
            if (text.charAt(at) != '§') return -1;
            int digit = Character.digit(text.charAt(at + 1), 16);
            if (digit < 0) return -1;
            value = value << 4 | digit;
        }
        return value;
    }
}
