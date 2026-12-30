package codes.castled.allium.chatshare;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Read-only public preview, with no live game objects, NBT, commands or container contents. */
public final class ChatShare {
    public final String player, type;
    public final List<Item> items;

    public ChatShare(String player, String type, List<Item> items) {
        this.player = Objects.requireNonNull(player);
        this.type = Objects.requireNonNull(type);
        this.items = Collections.unmodifiableList(new ArrayList<>(items));
    }

    /** Inventory slots use 0–8 for hotbar, 9–35 for storage, 36–39 for armor and 40 for offhand. */
    public static final class Item {
        public final int slot, count, damage, maxDamage;
        public final String id, name;
        public final boolean enchanted;

        public Item(int slot, String id, String name, int count, int damage, int maxDamage, boolean enchanted) {
            this.slot = slot;
            this.id = Objects.requireNonNull(id);
            this.name = name == null ? "" : name;
            this.count = count;
            this.damage = damage;
            this.maxDamage = maxDamage;
            this.enchanted = enchanted;
        }
    }
}
