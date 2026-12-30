package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeYaml;

/** Native clients can inspect the captured stacks without opening a live container. */
final class NativeShareText {
    private static final int PER_PAGE = 10;

    private NativeShareText() {}

    static NativeText render(ChatShare share, NativeYaml config) {
        int limit = Math.max(8, Math.min(64, config.getInt("chat.item.max-name-length", 40)));
        if (share.type.equals("item") || share.type.equals("offhand")) {
            ChatShare.Item held = share.items.get(0);
            String format = config.getString("chat.item.format", "&7[&f{item}{amount}&7]");
            if (!format.contains("{item}")) format = "&7[&f{item}{amount}&7]";
            String text = NativeConfig.formatColors(format)
                    .replace("{amount}", held.count > 1 ? " x" + held.count : "")
                    .replace("{item}", name(held, limit));
            String hover = describe(held, 80) + "\n§8" + held.id;
            return new NativeText().append(text, null, false, hover);
        }

        String type = share.type.equals("inv") ? "inventory" : share.type;
        String title = type.equals("ender") ? "Ender Chest" : NativeNames.title(type);
        String format = config.getString("chat.inventory." + type + "-format", "&7[&f{player}'s " + title + "&7]");
        String label = NativeConfig.formatColors(format).replace("{player}", share.player);
        NativeText out = new NativeText();
        int pages = Math.max(1, (share.items.size() + PER_PAGE - 1) / PER_PAGE);
        for (int page = 0; page < pages; page++) {
            StringBuilder hover = new StringBuilder(label);
            if (pages > 1) hover.append(" §8").append(page + 1).append('/').append(pages);
            if (share.items.isEmpty()) hover.append("\n§7Empty");
            for (int i = page * PER_PAGE; i < Math.min((page + 1) * PER_PAGE, share.items.size()); i++) {
                ChatShare.Item item = share.items.get(i);
                hover.append("\n§7").append(slot(item.slot)).append("  ").append(describe(item, limit));
            }
            out.append(page == 0 ? label : "§7[" + (page + 1) + "]", null, false, hover.toString());
        }
        return out;
    }

    private static String slot(int slot) {
        switch (slot) {
            case 36: return "Boots";
            case 37: return "Legs";
            case 38: return "Chest";
            case 39: return "Head";
            case 40: return "Offhand";
            default: return Integer.toString(slot + 1);
        }
    }

    private static String name(ChatShare.Item item, int limit) {
        return NativeChatTokens.cut(NativeNames.item(item.id, item.name), limit);
    }

    private static String describe(ChatShare.Item item, int limit) {
        return "§f" + name(item, limit) + " §7x" + item.count
                + (item.enchanted ? " §d✦" : "")
                + (item.maxDamage > 0 ? " §a" + Math.max(0, item.maxDamage - item.damage) + "/" + item.maxDamage : "");
    }
}
