package codes.castled.allium.discord.bridge;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShare.Item;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Headless drawing from immutable snapshots. Each render owns its open packs and image caches. */
public final class InventoryRenderer {
    private static final int PAD = 24, CELL = 92, STEP = 100, TOP = 94, SECTION_GAP = 22;
    private static final int GRID_WIDTH = 2 * PAD + 8 * STEP + CELL;
    private static final int STORAGE_HEIGHT = 2 * STEP + CELL;
    private static final int PLAYER_LIMIT = 24, PLAYER_ROW = 56;
    private static final int WHITE = 0xf5f6fc, MUTED = 0xb4bccf, VIOLET = 0xceb1ff;
    private static final String[] ARMOR = {"helmet", "chestplate", "leggings", "boots"};
    private final List<Path> packs;

    /** Optional pack root, assets directory, ZIP or client JAR supplied by the server owner. */
    public InventoryRenderer(Path assets) {
        this(assets == null ? List.of() : List.of(assets));
    }

    private InventoryRenderer(List<Path> packs) {
        this.packs = List.copyOf(packs);
    }

    /** Resource packs in descending priority, usually a server pack followed by the vanilla client. */
    public static InventoryRenderer fromPacks(List<Path> paths) {
        return new InventoryRenderer(paths);
    }

    public byte[] render(ChatShare share) {
        boolean inventory = "inv".equals(share.type), ender = "ender".equals(share.type);
        boolean armor = "armor".equals(share.type), offhand = "offhand".equals(share.type);
        boolean single = !inventory && !ender && !armor;
        String title = inventory ? "Inventory" : ender ? "Ender Chest" : armor ? "Armor" : offhand ? "Offhand" : "Held Item";
        Item[] slots = new Item[inventory ? 41 : ender ? 27 : armor ? 4 : 1];
        int occupied = 0;
        for (int i = 0; i < Math.min(82, share.items.size()); i++) {
            Item item = share.items.get(i);
            if (item == null || item.count <= 0 || "minecraft:air".equals(item.id) || "air".equals(item.id)) continue;
            if (offhand && item.slot != 40) continue;
            int slot = single ? 0 : armor ? 39 - item.slot : item.slot;
            if (slot < 0 || slot >= slots.length || slots[slot] != null) continue;
            slots[slot] = item;
            occupied++;
        }

        int width = single ? 748 : armor ? 2 * PAD + 3 * STEP + CELL : GRID_WIDTH;
        int height = TOP + PAD + (single ? 146 : armor ? CELL : STORAGE_HEIGHT);
        if (inventory) height += 2 * (CELL + SECTION_GAP);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        try (InventoryTextures textures = new InventoryTextures(packs)) {
            header(g, width, clean(share.player), title, single || armor ? "" : occupied + " / " + slots.length);
            if (single) {
                detail(g, textures, slots[0], width);
            } else {
                if (inventory || armor) {
                    for (int i = 0; i < 4; i++) {
                        cell(g, textures, slots[armor ? i : 39 - i], PAD + STEP * i, TOP, false, ARMOR[i]);
                    }
                }
                if (inventory) {
                    cell(g, textures, slots[40], PAD + STEP * 4 + 14, TOP, false, "shield");
                    legend(g, slots);
                }
                if (ender || inventory) {
                    int y = TOP + (inventory ? CELL + SECTION_GAP : 0);
                    for (int i = 0; i < 27; i++) {
                        cell(g, textures, slots[ender ? i : i + 9], PAD + STEP * (i % 9), y + STEP * (i / 9), false, null);
                    }
                    if (inventory) {
                        int hotbar = y + STORAGE_HEIGHT + SECTION_GAP;
                        for (int i = 0; i < 9; i++) cell(g, textures, slots[i], PAD + STEP * i, hotbar, true, null);
                    }
                }
            }
        } finally {
            g.dispose();
        }
        return png(image);
    }

    /** Display players in the host's order. A large server never needs an unbounded image. */
    public byte[] playerList(String server, Map<String, Integer> players) {
        int total = players.size(), visible = Math.min(total, PLAYER_LIMIT);
        int columns = visible > 8 ? 2 : 1;
        int rows = Math.max(1, (visible + columns - 1) / columns);
        int width = columns == 2 ? GRID_WIDTH : 676;
        int height = TOP + rows * PLAYER_ROW + PAD + (total > visible ? 46 : 0);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        try {
            String name = clean(server);
            header(g, width, name.isEmpty() ? "Server" : name, "Player List", total + " online");
            int columnWidth = (width - 2*PAD - (columns-1)*16) / columns;
            int index = 0;
            for (Map.Entry<String, Integer> player : players.entrySet()) {
                if (index >= visible) break;
                int x = PAD + (index / rows) * (columnWidth + 16);
                int y = TOP + (index % rows) * PLAYER_ROW;
                playerRow(g, clean(player.getKey()), player.getValue(), x, y, columnWidth);
                index++;
            }
            if (total == 0 || total > visible) {
                String summary = total == 0 ? "No players online" : "+ " + (total - visible) + " more online";
                text(g, 21, MUTED);
                g.drawString(summary, (width-g.getFontMetrics().stringWidth(summary))/2, height-PAD-19);
            }
        } finally {
            g.dispose();
        }
        return png(image);
    }

    private static void playerRow(Graphics2D g, String player, Integer ping, int x, int y, int width) {
        ink(g, 0x262b3e);
        g.fillRoundRect(x, y, width, PLAYER_ROW-6, 15, 15);
        // Symmetric pixel badges make players easy to pick out without looking up skins.
        int seed = player.hashCode() * 0x9e3779b9;
        g.setColor(Color.getHSBColor((seed >>> 16) / 65536f, 0.42f, 0.93f));
        for (int row = 0; row < 5; row++) {
            for (int col = 0; col < 5; col++) {
                int bit = row * 3 + Math.min(col, 4-col);
                if ((seed & (1 << bit)) != 0 || bit == 8) g.fillRect(x+14+col*6, y+10+row*6, 6, 6);
            }
        }
        text(g, 21, WHITE);
        g.drawString(fit(g, player, width-198), x+58, y+32);
        int ms = ping == null ? -1 : ping;
        String latency = ms < 0 ? "—" : (ms > 9999 ? "9999+" : Integer.toString(ms)) + " ms";
        text(g, 17, MUTED);
        g.drawString(latency, x+width-52-g.getFontMetrics().stringWidth(latency), y+31);
        int bars = ms < 0 ? 0 : ms < 70 ? 4 : ms < 130 ? 3 : ms < 220 ? 2 : 1;
        for (int i = 0; i < 4; i++) {
            ink(g, i >= bars ? 0x474e65 : bars >= 3 ? 0x68d7ab : bars == 2 ? 0xffc769 : 0xff796f);
            int h = 6 + i*5;
            g.fillRoundRect(x+width-40+i*7, y+35-h, 5, h, 3, 3);
        }
    }

    private static Graphics2D canvas(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, new Color(0x1d2030), image.getWidth(), image.getHeight(), new Color(0x101420)));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        return g;
    }

    private static byte[] png(BufferedImage image) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(image, "png", output)) throw new IOException("No PNG writer available");
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not encode shared inventory", failure);
        }
        return bytes.toByteArray();
    }

    private static void header(Graphics2D g, int width, String player, String title, String count) {
        // A small allium in bloom.
        ink(g, 0x82d2af);
        g.fillRoundRect(45, 39, 5, 24, 4, 4);
        g.fillPolygon(new int[]{47,33,37,47}, new int[]{62,49,59,63}, 4);
        g.fillPolygon(new int[]{48,62,58,48}, new int[]{58,45,55,61}, 4);
        for (int i = 0; i < 7; i++) {
            double angle = 2 * Math.PI * i / 7;
            ink(g, i < 3 ? 0xb295f2 : VIOLET);
            g.fillOval(40 + (int)Math.round(11 * Math.cos(angle)), 25 + (int)Math.round(11 * Math.sin(angle)), 15, 15);
        }
        ink(g, 0xf1e5ff);
        g.fillOval(41, 26, 13, 13);
        text(g, 23, MUTED);
        int right = width - PAD;
        if (!count.isEmpty()) {
            right -= g.getFontMetrics().stringWidth(count);
            g.drawString(count, right, 51);
            right -= PAD;
        }
        text(g, 26, VIOLET);
        int titleWidth = g.getFontMetrics().stringWidth(title);
        text(g, 31, WHITE);
        String name = fit(g, player.isEmpty() ? "Player" : player, right - 80 - 39 - titleWidth);
        g.drawString(name, 80, 52);
        int at = 80 + g.getFontMetrics().stringWidth(name);
        ink(g, 0x49506b);
        g.fillRoundRect(at + 18, 26, 2, 30, 2, 2);
        text(g, 26, VIOLET);
        g.drawString(title, at + 39, 51);
        ink(g, 0x34384d);
        g.fillRect(PAD, TOP - 15, width - 2 * PAD, 1);
    }

    private static void legend(Graphics2D g, Item[] slots) {
        int enchanted = 0;
        for (Item slot : slots) if (slot != null && slot.enchanted) enchanted++;
        int x = 579;
        star(g, x+15, TOP+27, 12);
        text(g, 21, MUTED);
        g.drawString("Enchanted (" + enchanted + ")", x+44, TOP+34);
        ink(g, 0x495269);
        g.fillRoundRect(x, TOP+62, 31, 7, 6, 6);
        ink(g, 0x68d7ab);
        g.fillRoundRect(x, TOP+62, 22, 7, 6, 6);
        text(g, 21, MUTED);
        g.drawString("Durability", x+44, TOP+73);
    }

    private static void cell(Graphics2D g, InventoryTextures textures, Item item, int x, int y, boolean hotbar, String ghost) {
        tray(g, x, y, CELL, item, hotbar);
        if (item == null) {
            if (ghost != null) {
                BufferedImage slot = textures.emptySlot(ghost);
                if (slot == null) InventoryGlyphs.draw(g, "minecraft:" + ghost, x+19, y+19, 54, true);
                else {
                    var composite = g.getComposite();
                    g.setComposite(AlphaComposite.SrcOver.derive(0.45f));
                    sprite(g, slot, x+22, y+22, 48);
                    g.setComposite(composite);
                }
            }
            return;
        }
        if (!icon(g, textures, item, x+14, y+12, 64)) label(g, display(item), x, y, item.count > 1);
        if (item.enchanted) star(g, x+13, y+14, 9);
        if (item.maxDamage > 0) durability(g, item, x+10, y+80, CELL-20);
        if (item.count > 1) {
            String amount = quantity(item.count);
            text(g, amount.length() > 3 ? 20 : 25, WHITE);
            int width = g.getFontMetrics().stringWidth(amount);
            int base = y + (item.maxDamage > 0 ? 75 : 84);
            int start = x + CELL - 7 - width;
            g.setColor(new Color(0xDA10121c, true));
            g.fillRoundRect(start-4, base-22, width+8, 26, 9, 9);
            ink(g, WHITE);
            g.drawString(amount, start, base);
        }
    }

    private static void tray(Graphics2D g, int x, int y, int size, Item item, boolean hotbar) {
        boolean enchanted = item != null && item.enchanted;
        ink(g, enchanted ? 0xa482eb : hotbar ? 0x61718b : item == null ? 0x35394c : 0x4b516a);
        g.fillRoundRect(x, y, size, size, 19, 19);
        int rim = enchanted ? 3 : 2;
        int top = enchanted ? 0x453360 : hotbar ? 0x344057 : item == null ? 0x222637 : 0x31384d;
        int bottom = enchanted ? 0x2c284a : hotbar ? 0x222d41 : item == null ? 0x1d2131 : 0x252a3c;
        g.setPaint(new GradientPaint(x, y, new Color(top), x+size, y+size, new Color(bottom)));
        g.fillRoundRect(x+rim, y+rim, size-2*rim, size-2*rim, 16, 16);
    }

    private static void detail(Graphics2D g, InventoryTextures textures, Item item, int width) {
        tray(g, PAD, TOP, 146, item, false);
        int x = 196;
        if (item == null) {
            text(g, 32, MUTED);
            g.drawString("Empty", x, TOP+85);
            return;
        }
        if (!icon(g, textures, item, PAD+17, TOP+17, 112)) {
            text(g, 52, VIOLET);
            String name = display(item);
            String initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
            g.drawString(initial, PAD+(146-g.getFontMetrics().stringWidth(initial))/2, TOP+92);
        }
        if (item.enchanted) star(g, PAD+18, TOP+18, 13);
        String qty = "×" + quantity(item.count);
        text(g, 25, VIOLET);
        int right = width-PAD-g.getFontMetrics().stringWidth(qty);
        g.drawString(qty, right, TOP+40);
        text(g, 32, WHITE);
        g.drawString(fit(g, display(item), right-x-14), x, TOP+41);
        text(g, 20, MUTED);
        String key = InventoryTextures.key(item.id);
        if (!key.isEmpty()) g.drawString(fit(g, key, width-PAD-x), x, TOP+76);
        if (item.maxDamage > 0) {
            durability(g, item, x, TOP+109, 246);
            text(g, 19, WHITE);
            g.drawString(fit(g, remaining(item) + " / " + item.maxDamage, width-PAD-x-267), x+267, TOP+120);
        } else if (item.enchanted) {
            text(g, 21, VIOLET);
            g.drawString("Enchanted", x, TOP+118);
        }
    }

    private static boolean icon(Graphics2D g, InventoryTextures textures, Item item, int x, int y, int size) {
        BufferedImage image = textures.icon(item.id);
        if (image == null) return InventoryGlyphs.draw(g, InventoryTextures.key(item.id), x, y, size, false);
        sprite(g, image, x, y, size);
        return true;
    }

    private static void sprite(Graphics2D g, BufferedImage image, int x, int y, int size) {
        double scale = size / (double)Math.max(image.getWidth(), image.getHeight());
        int w = Math.max(1, (int)Math.round(scale * image.getWidth()));
        int h = Math.max(1, (int)Math.round(scale * image.getHeight()));
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(image, x+(size-w)/2, y+(size-h)/2, w, h, null);
    }

    private static int remaining(Item item) {
        return item.maxDamage - Math.max(0, Math.min(item.damage, item.maxDamage));
    }

    private static void durability(Graphics2D g, Item item, int x, int y, int w) {
        double value = remaining(item) / (double)item.maxDamage;
        ink(g, 0x101320);
        g.fillRoundRect(x-1, y-1, w+2, 8, 6, 6);
        ink(g, value > 0.5 ? 0x68d7ab : value > 0.2 ? 0xffc769 : 0xff796f);
        g.fillRoundRect(x, y, (int)Math.round(w * value), 6, 6, 6);
    }

    private static void star(Graphics2D g, int x, int y, int r) {
        int d = r/3;
        ink(g, 0xe8dcff);
        g.fillPolygon(new int[]{x,x+d,x+r,x+d,x,x-d,x-r,x-d}, new int[]{y-r,y-d,y,y+d,y+r,y+d,y,y-d}, 8);
    }

    private static String display(Item item) {
        String name = clean(item.name);
        if (!name.isEmpty()) return name;
        String key = InventoryTextures.key(item.id);
        if (key.isEmpty()) return "Unknown";
        StringBuilder result = new StringBuilder();
        for (String word : key.substring(key.indexOf(':')+1).split("[_./-]")) {
            if (word.isEmpty()) continue;
            if (result.length() > 0) result.append(' ');
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.length() == 0 ? "Unknown" : result.toString();
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        return raw.substring(0, Math.min(raw.length(), 100)).replaceAll("§.|[\\p{Cc}\\p{Cf}]", "").trim();
    }

    private static String quantity(int count) {
        return count > 9999 ? "9999+" : Integer.toString(count);
    }

    private static void label(Graphics2D g, String name, int x, int y, boolean hasCount) {
        text(g, 15, WHITE);
        FontMetrics metrics = g.getFontMetrics();
        List<String> lines = new ArrayList<>();
        String current = "";
        for (String word : name.split(" +")) {
            String next = current.isEmpty() ? word : current + " " + word;
            if (metrics.stringWidth(next) > CELL-10 && !current.isEmpty() && lines.size() < 2) {
                lines.add(current);
                current = word;
            } else current = next;
        }
        lines.add(current);
        int baseline = y + (hasCount ? 41 : 49) - (lines.size()-1)*9;
        for (String line : lines) {
            String shown = fit(g, line, CELL-10);
            g.drawString(shown, x+(CELL-metrics.stringWidth(shown))/2, baseline);
            baseline += 18;
        }
    }

    private static String fit(Graphics2D g, String value, int width) {
        FontMetrics metrics = g.getFontMetrics();
        if (metrics.stringWidth(value) <= width) return value;
        int end = value.length();
        while (end > 0 && metrics.stringWidth(value.substring(0,end) + "…") > width) {
            end = value.offsetByCodePoints(end, -1);
        }
        return value.substring(0, end) + "…";
    }

    private static void ink(Graphics2D g, int color) {
        g.setColor(new Color(color));
    }

    private static void text(Graphics2D g, int size, int color) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, size));
        ink(g, color);
    }
}
