package codes.castled.allium.chat;

import codes.castled.allium.gui.GuiIcons;
import codes.castled.allium.moderation.InspectionLayout;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * [inv] and [ender]: a copy of the writer's inventory or ender chest, taken as the message is sent,
 * that anyone who sees the line opens read-only with {@code /chatview <id>}. Copies live in memory
 * for {@code chat.inventory.keep-minutes}, as chat history does, so they never crowd /restore's
 * snapshots out of its per-player limit.
 */
final class ChatSnapshots implements Listener {

    enum Kind { INVENTORY, ENDER }

    /** One shared copy; {@code held} is the selected hotbar slot for an inventory, else -1. */
    record Shared(String id, UUID owner, String ownerName, Kind kind, ItemStack[] items, int held, long at) {}

    /** The read-only window a copy opens in. */
    static final class View implements InventoryHolder {
        final Shared shared;
        Inventory inventory;

        View(Shared shared) {
            this.shared = shared;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }
    }

    /** The most copies kept at once; the oldest go first. */
    static final int MAX_SHARED = 500;
    private static final char[] ID_CHARS = "abcdefghijkmnpqrstuvwxyz23456789".toCharArray();

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Shared> shared = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Shared> eldest) {
            return size() > MAX_SHARED;
        }
    };

    /** Copies {@code owner}'s inventory or ender chest now; on the owner's thread. */
    Shared take(Player owner, Kind kind, long now) {
        ItemStack[] items;
        int held = -1;
        if (kind == Kind.INVENTORY) {
            PlayerInventory inventory = owner.getInventory();
            items = new ItemStack[InspectionLayout.INVSEE_PLAYER_SLOT_COUNT];
            for (int slot = 0; slot < items.length; slot++) items[slot] = copy(inventory.getItem(slot));
            held = inventory.getHeldItemSlot();
        } else {
            ItemStack[] contents = owner.getEnderChest().getContents();
            items = new ItemStack[InspectionLayout.ENDERCHEST_GUI_SIZE];
            for (int slot = 0; slot < items.length && slot < contents.length; slot++) items[slot] = copy(contents[slot]);
        }
        Shared copy = new Shared(newId(), owner.getUniqueId(), owner.getName(), kind, items, held, now);
        synchronized (shared) {
            shared.put(copy.id(), copy);
        }
        return copy;
    }

    /** The copy {@code id} names, or null when there is none or it is older than {@code keepMillis}. */
    @Nullable Shared find(String id, long now, long keepMillis) {
        synchronized (shared) {
            Shared copy = shared.get(id);
            if (copy == null) return null;
            if (now - copy.at() > keepMillis) {
                shared.remove(id);
                return null;
            }
            return copy;
        }
    }

    void clear() {
        synchronized (shared) {
            shared.clear();
        }
    }

    /** Opens {@code copy} for {@code viewer}, read-only; on the viewer's thread. */
    void open(Server server, Player viewer, Shared copy) {
        View view = new View(copy);
        Inventory inventory;
        if (copy.kind() == Kind.ENDER) {
            inventory = server.createInventory(view, InspectionLayout.ENDERCHEST_GUI_SIZE, title(copy.ownerName() + "'s Ender Chest"));
            for (int slot = 0; slot < copy.items().length; slot++) inventory.setItem(slot, copy(copy.items()[slot]));
        } else {
            inventory = server.createInventory(view, InspectionLayout.INVSEE_GUI_SIZE, title(copy.ownerName() + "'s Inventory"));
            for (int slot = 0; slot < copy.items().length; slot++) {
                inventory.setItem(InspectionLayout.toGuiSlot(InspectionLayout.InspectionType.INVSEE, slot, copy.held()), copy(copy.items()[slot]));
            }
            paint(inventory, copy.held());
        }
        view.inventory = inventory;
        viewer.openInventory(inventory);
    }

    /** Empty armor, offhand and main-hand cells show what goes there; the spare cells are filler. */
    private static void paint(Inventory inventory, int held) {
        for (int pSlot = 36; pSlot <= 40; pSlot++) {
            int gui = InspectionLayout.toGuiSlot(InspectionLayout.InspectionType.INVSEE, pSlot);
            if (empty(inventory.getItem(gui))) {
                inventory.setItem(gui, GuiIcons.icon(GuiIcons.equipmentIcon(pSlot), "§7Empty "
                        + InspectionLayout.slotLabel(InspectionLayout.InspectionType.INVSEE, pSlot).replace("armor[", "").replace("]", ""), List.of()));
            }
        }
        if (empty(inventory.getItem(InspectionLayout.MAIN_HAND_GUI_SLOT))) {
            inventory.setItem(InspectionLayout.MAIN_HAND_GUI_SLOT, GuiIcons.icon(GuiIcons.Icon.SWORD, "§7Main hand", List.of("§7Empty")));
        }
        for (int gui = InspectionLayout.INVSEE_LOCKED_START + 1; gui <= InspectionLayout.INVSEE_LOCKED_END; gui++) {
            inventory.setItem(gui, GuiIcons.icon(GuiIcons.Icon.FILLER, " ", List.of()));
        }
        int marker = InspectionLayout.heldMarkerGuiSlot(InspectionLayout.InspectionType.INVSEE, held);
        if (marker >= 0) inventory.setItem(marker, GuiIcons.icon(GuiIcons.Icon.FILLER, "§7Held: in the main hand", List.of()));
    }

    /** Nothing moves in or out of a shared copy. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof View) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof View) event.setCancelled(true);
    }

    private String newId() {
        char[] id = new char[10];
        for (int i = 0; i < id.length; i++) id[i] = ID_CHARS[random.nextInt(ID_CHARS.length)];
        return new String(id);
    }

    private static boolean empty(@Nullable ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    private static @Nullable ItemStack copy(@Nullable ItemStack item) {
        return empty(item) ? null : item.clone();
    }

    private static String title(String text) {
        return text.length() <= InspectionLayout.MAX_GUI_TITLE_LENGTH ? text : text.substring(0, InspectionLayout.MAX_GUI_TITLE_LENGTH - 1) + "…";
    }
}
