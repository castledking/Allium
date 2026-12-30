package codes.castled.allium.command.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.explosion.MeteorService;
import codes.castled.allium.explosion.MeteorType;
import codes.castled.allium.explosion.RegenerationService;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A five-row, read-only menu. Two comets chase each other around its perimeter. */
final class MeteorMenu implements Listener {
    private static final int[] EDGE = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 17, 26, 35,
            44, 43, 42, 41, 40, 39, 38, 37, 36, 27, 18, 9
    };
    private static final int FIRST_POWER = 20;
    private static final int LAUNCH = 31;
    private static final Material BACKGROUND = Material.BLACK_STAINED_GLASS_PANE;

    private enum Theme {
        FIRE(MeteorType.FIRE, 11, Messages.METEOR_MENU_FIRE, Material.FIRE_CHARGE, Material.BLAZE_POWDER,
                Material.YELLOW_STAINED_GLASS_PANE, Material.ORANGE_STAINED_GLASS_PANE,
                Material.RED_STAINED_GLASS_PANE, Material.BROWN_STAINED_GLASS_PANE),
        ICE(MeteorType.ICE, 13, Messages.METEOR_MENU_ICE, Material.BLUE_ICE, Material.SNOWBALL,
                Material.WHITE_STAINED_GLASS_PANE, Material.LIGHT_BLUE_STAINED_GLASS_PANE,
                Material.CYAN_STAINED_GLASS_PANE, Material.BLUE_STAINED_GLASS_PANE),
        VOID(MeteorType.VOID, 15, Messages.METEOR_MENU_VOID, Material.ENDER_EYE, Material.ENDER_PEARL,
                Material.PINK_STAINED_GLASS_PANE, Material.MAGENTA_STAINED_GLASS_PANE,
                Material.PURPLE_STAINED_GLASS_PANE, Material.BLUE_STAINED_GLASS_PANE);

        final MeteorType type;
        final int slot;
        final Messages label;
        final Material icon;
        final Material powerIcon;
        final Material[] trail;

        Theme(MeteorType type, int slot, Messages label, Material icon, Material powerIcon,
              Material head, Material bright, Material dim, Material tail) {
            this.type = type;
            this.slot = slot;
            this.label = label;
            this.icon = icon;
            this.powerIcon = powerIcon;
            this.trail = new Material[]{head, bright, bright, dim, dim, tail};
        }
    }

    private static final class Session implements InventoryHolder {
        final Player player;
        final Map<Material, ItemStack> panes = new EnumMap<>(Material.class);
        final Material[] shown = new Material[EDGE.length];
        Inventory inventory;
        Theme theme = Theme.FIRE;
        int power;
        int head = 3;
        TaskHandle animation = TaskHandle.NONE;
        TaskHandle launch = TaskHandle.NONE;

        Session(Player player, int power) {
            this.player = player;
            this.power = power;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        boolean viewing() {
            return player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == this;
        }

        void cancel() {
            animation.cancel();
            launch.cancel();
        }

        void border() {
            // Half a lap between heads. Change only the panes where the color moved.
            for (int i = 0; i < EDGE.length; i++) {
                int distance = Math.floorMod(head - i, EDGE.length / 2);
                Material color = distance < theme.trail.length ? theme.trail[distance] : BACKGROUND;
                if (shown[i] == color) continue;
                shown[i] = color;
                inventory.setItem(EDGE[i], panes.computeIfAbsent(color, pane -> item(pane, 1, " ", false)));
            }
        }
    }

    private final PluginStart plugin;
    private final RegenerationService regeneration;
    private final MeteorService meteors;
    private final Map<Player, Session> open = new ConcurrentHashMap<>();
    private volatile boolean closed;

    MeteorMenu(PluginStart plugin, RegenerationService regeneration, MeteorService meteors) {
        this.plugin = plugin;
        this.regeneration = regeneration;
        this.meteors = meteors;
    }

    void enable() {
        closed = false;
        plugin.getServer().getPluginManager().registerEvents(this, PluginStart.bukkitPlugin(plugin));
    }

    void disable() {
        closed = true;
        HandlerList.unregisterAll(this);
        for (Session menu : open.values()) {
            if (!open.remove(menu.player, menu)) continue;
            menu.cancel();
            if (!BukkitServerThread.isFolia() || plugin.isEnabled()) {
                UtilitySupport.onOwner(plugin, menu.player, () -> {
                    if (menu.viewing()) menu.player.closeInventory();
                });
            }
        }
    }

    void open(Player player) {
        if (closed || !player.isOnline()) return;
        var settings = regeneration.settings().meteor();
        Session menu = new Session(player, settings.defaultPower());
        menu.inventory = plugin.getServer().createInventory(menu, 45, text(player, Messages.METEOR_MENU_TITLE));
        ItemStack filler = item(BACKGROUND, 1, " ", false);
        menu.panes.put(BACKGROUND, filler);
        for (int row = 1; row <= 3; row++) {
            for (int col = 1; col <= 7; col++) menu.inventory.setItem(row * 9 + col, filler);
        }
        render(menu);
        InventoryView view = player.openInventory(menu.inventory);
        if (view == null || view.getTopInventory().getHolder() != menu) return;
        Session previous = open.put(player, menu);
        if (previous != null) previous.cancel();
        long period = settings.borderTicks() * TaskScheduler.MILLIS_PER_TICK;
        menu.animation = plugin.getScheduler().repeatOn(BukkitServerThread.entity(plugin, player), () -> {
            if (closed || !menu.viewing()) {
                open.remove(player, menu);
                return false;
            }
            menu.head = (menu.head + 1) % (EDGE.length / 2);
            menu.border();
            return true;
        }, period, period);
    }

    private void render(Session menu) {
        Player player = menu.player;
        String selected = "\n\n" + text(player, Messages.METEOR_MENU_SELECTED);
        String select = "\n\n" + text(player, Messages.METEOR_MENU_SELECT);
        String typeName = "";
        for (Theme theme : Theme.values()) {
            boolean active = theme == menu.theme;
            String label = text(player, theme.label);
            if (active) typeName = label.split("\n", 2)[0];
            menu.inventory.setItem(theme.slot, item(theme.icon, 1, label + (active ? selected : select), active));
        }
        var settings = regeneration.settings().meteor();
        for (int power = 1; power <= 5; power++) {
            boolean active = power == menu.power;
            String bar = menu.theme.type.color() + "■".repeat(power) + "&8" + "■".repeat(5 - power);
            String label = text(player, Messages.METEOR_MENU_POWER, "{power}", Integer.toString(power),
                    "{bar}", bar, "{radius}", Integer.toString(settings.radius(power)));
            menu.inventory.setItem(FIRST_POWER + power - 1,
                    item(menu.theme.powerIcon, power, label + (active ? selected : select), active));
        }
        menu.inventory.setItem(LAUNCH, item(Material.NETHER_STAR, 1, text(player, Messages.METEOR_MENU_LAUNCH,
                "{type}", typeName, "{power}", Integer.toString(menu.power)), false));
        menu.border();
    }

    private String text(Player player, Messages key, String... replacements) {
        return MessageManager.colorize(plugin.getMessageManager().resolveFor(player, key, replacements));
    }

    @SuppressWarnings("deprecation")
    private static ItemStack item(Material icon, int amount, String text, boolean selected) {
        ItemStack stack = new ItemStack(icon, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return stack;
        String[] lines = text.split("\n", -1);
        meta.setDisplayName(lines[0]);
        if (lines.length > 1) meta.setLore(Arrays.asList(lines).subList(1, lines.length));
        if (selected) {
            Enchantment glow = Enchantment.getByKey(NamespacedKey.minecraft("unbreaking"));
            if (glow != null) {
                meta.addEnchant(glow, 1, true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            }
        }
        stack.setItemMeta(meta);
        return stack;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Session menu)) return;
        event.setCancelled(true);
        Player player = menu.player;
        if (closed || event.getWhoClicked() != player || open.get(player) != menu || menu.launch != TaskHandle.NONE
                || (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT)) return;
        int slot = event.getRawSlot();
        if (slot == LAUNCH) {
            // Bukkit forbids closing an inventory from its click handler. A close before the next tick aborts.
            menu.launch = BukkitServerThread.runFor(plugin, plugin.getScheduler(), player, () -> {
                if (closed || open.get(player) != menu || !menu.viewing()) return;
                player.closeInventory();
                meteors.launch(player, menu.theme.type, menu.power);
            }, () -> open.remove(player, menu), 0L);
            return;
        }
        if (slot >= FIRST_POWER && slot < FIRST_POWER + 5) {
            menu.power = slot - FIRST_POWER + 1;
        } else {
            for (Theme theme : Theme.values()) {
                if (theme.slot == slot) menu.theme = theme;
            }
            if (menu.theme.slot != slot) return;
        }
        render(menu);
        player.playSound(player.getLocation(), "minecraft:ui.button.click", 0.45F, 0.75F + menu.power * 0.14F);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Session) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Session menu && open.remove(menu.player, menu)) menu.cancel();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Session menu = open.remove(event.getPlayer());
        if (menu != null) menu.cancel();
    }
}
