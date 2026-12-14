package codes.castled.allium.legacy;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.TreeType;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Java 8 / 1.12.2-1.19.4 essentials utilities, item editing, world tools, and fun commands:
 * {@code /repair}, {@code /disposal}, {@code /anvil}, {@code /grindstone}, {@code /cartographytable},
 * {@code /stonecutter}, {@code /loom}, {@code /smithing}, {@code /rename}, {@code /lore}, {@code /enchant},
 * {@code /itemflag}, {@code /more}, {@code /itemdb}, {@code /condense}, {@code /book}, {@code /skull},
 * {@code /give}, {@code /i}, {@code /xp}, {@code /ext}, {@code /burn}, {@code /smite}, {@code /nv},
 * {@code /glow}, {@code /pvp}, {@code /rest}, {@code /compass}, {@code /ptime}, {@code /pweather},
 * {@code /break}, {@code /spawner}, {@code /tree}, {@code /bigtree}, {@code /remove}, {@code /spawnmob},
 * {@code /gc}, {@code /broadcastworld}, {@code /info}, {@code /help}, {@code /fireball}, {@code /antioch},
 * {@code /explode}.
 */
final class LegacyUtilitiesModule implements Listener {

    private final JavaPlugin plugin;
    private final LegacyBukkitRuntime runtime;
    private final LegacyRecipeCommand recipes;
    private final LegacyFireworkCommand fireworks;
    private final LegacyPotionCommand potions;
    private final Set<UUID> pvpDisabled = new HashSet<UUID>();

    LegacyUtilitiesModule(JavaPlugin plugin, LegacyBukkitRuntime runtime) {
        this.recipes = new LegacyRecipeCommand(plugin.getServer());
        this.fireworks = new LegacyFireworkCommand(runtime.configManager(), runtime.messageManager());
        this.potions = new LegacyPotionCommand(runtime.messageManager());
        this.plugin = plugin;
        this.runtime = runtime;
    }

    private void send(CommandSender recipient, String message) {
        runtime.send(recipient, message);
    }

    void disable() {
        pvpDisabled.clear();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPvpDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player)) return;
        Player victim = (Player) event.getEntity();
        Player attacker = null;
        if (event.getDamager() instanceof Player) {
            attacker = (Player) event.getDamager();
        } else if (event.getDamager() instanceof Projectile) {
            Projectile proj = (Projectile) event.getDamager();
            if (proj.getShooter() instanceof Player) {
                attacker = (Player) proj.getShooter();
            }
        }
        if (attacker == null || attacker.equals(victim)) return;
        if (pvpDisabled.contains(victim.getUniqueId()) || pvpDisabled.contains(attacker.getUniqueId())) {
            event.setCancelled(true);
            send(attacker, ChatColor.RED + "PvP is disabled for one of you.");
        }
    }

    boolean handles(String name) {
        switch (name) {
            case "repair":
            case "recipe":
            case "firework":
            case "potion":
            case "disposal":
            case "anvil":
            case "grindstone":
            case "cartographytable":
            case "stonecutter":
            case "loom":
            case "smithing":
            case "rename":
            case "lore":
            case "enchant":
            case "itemflag":
            case "more":
            case "itemdb":
            case "condense":
            case "book":
            case "skull":
            case "give":
            case "i":
            case "ext":
            case "burn":
            case "smite":
            case "nv":
            case "glow":
            case "pvp":
            case "rest":
            case "ice":
            case "sudo":
            case "compass":
            case "ptime":
            case "pweather":
            case "break":
            case "spawner":
            case "tree":
            case "bigtree":
            case "remove":
            case "spawnmob":
            case "gc":
            case "broadcastworld":
            case "fireball":
            case "antioch":
            case "explode":
                return true;
            default:
                return false;
        }
    }

    boolean onCommand(CommandSender sender, String name, String[] args) {
        switch (name) {
            case "repair": return handleRepair(sender, args);
            case "recipe": return recipes.execute(sender, args);
            case "firework": return fireworks.execute(sender, args);
            case "potion": return potions.execute(sender, args);
            case "disposal": return handleDisposal(sender);
            case "anvil": return handleAnvil(sender, args);
            case "grindstone": return handleWorkstation(sender, "allium.grindstone", "openGrindstone", "Grindstone");
            case "cartographytable": return handleWorkstation(sender, "allium.cartographytable", "openCartographyTable", "Cartography Table");
            case "stonecutter": return handleWorkstation(sender, "allium.stonecutter", "openStonecutter", "Stonecutter");
            case "loom": return handleWorkstation(sender, "allium.loom", "openLoom", "Loom");
            case "smithing": return handleWorkstation(sender, "allium.smithing", "openSmithingTable", "Smithing Table");
            case "rename": return handleRename(sender, args);
            case "lore": return handleLore(sender, args);
            case "enchant": return handleEnchant(sender, args);
            case "itemflag": return handleItemFlag(sender, args);
            case "more": return handleMore(sender);
            case "itemdb": return handleItemDb(sender, args);
            case "condense": return handleCondense(sender);
            case "book": return handleBook(sender);
            case "skull": return handleSkull(sender, args);
            case "give": return handleGive(sender, args, false);
            case "i": return handleGive(sender, args, true);
            case "ext": return handleExt(sender, args);
            case "burn": return handleBurn(sender, args);
            case "smite": return handleSmite(sender, args);
            case "nv": return handleNightVision(sender, args);
            case "glow": return handleGlow(sender, args);
            case "pvp": return handlePvp(sender, args);
            case "rest": return handleRest(sender, args);
            case "ice": return handleIce(sender, args);
            case "sudo": return handleSudo(sender, args);
            case "compass": return handleCompass(sender);
            case "ptime": return handlePlayerTime(sender, args);
            case "pweather": return handlePlayerWeather(sender, args);
            case "break": return handleBreak(sender);
            case "spawner": return handleSpawner(sender, args);
            case "tree": return handleTree(sender, args, false);
            case "bigtree": return handleTree(sender, args, true);
            case "remove": return handleRemove(sender, args);
            case "spawnmob": return handleSpawnMob(sender, args);
            case "gc": return handleGc(sender);
            case "broadcastworld": return handleBroadcastWorld(sender, args);
            case "help": return handleHelp(sender, args);
            case "fireball": return handleFireball(sender);
            case "antioch": return handleAntioch(sender);
            case "explode": return handleExplode(sender, args);
            default: return false;
        }
    }

    List<String> onTabComplete(CommandSender sender, String name, String[] args, String prefix) {
        switch (name) {
            case "recipe":
                return args.length == 1 && sender.hasPermission("allium.recipe")
                        ? recipes.complete(prefix) : Collections.emptyList();
            case "firework":
                return sender.hasPermission("allium.firework") ? fireworks.complete(sender, args, prefix)
                        : Collections.emptyList();
            case "potion":
                return sender.hasPermission("allium.potion") ? potions.complete(sender, args, prefix)
                        : Collections.emptyList();
            case "repair":
                return args.length == 1 ? filter(Arrays.asList("hand", "all"), prefix) : Collections.<String>emptyList();
            case "lore":
                return args.length == 1 ? filter(Arrays.asList("add", "set", "remove", "clear"), prefix) : Collections.<String>emptyList();
            case "itemflag":
                if (args.length == 1) {
                    List<String> flags = new ArrayList<String>();
                    for (ItemFlag f : ItemFlag.values()) flags.add(f.name().toLowerCase(Locale.ROOT));
                    return filter(flags, prefix);
                }
                return Collections.emptyList();
            case "give":
                if (args.length == 1) return onlinePlayers(prefix);
                return Collections.emptyList();
            case "anvil":
                return args.length == 1 && sender.hasPermission("allium.anvil") && sender.hasPermission("allium.anvil.others")
                        ? runtime.teleportPlayerSuggestions(sender, prefix) : Collections.emptyList();
            case "ext":
            case "burn":
            case "smite":
            case "nv":
            case "glow":
            case "pvp":
            case "rest":
            case "ice":
            case "skull":
            case "explode":
                return args.length == 1 ? onlinePlayers(prefix) : Collections.<String>emptyList();
            case "sudo":
                if (args.length != 1) return Collections.emptyList();
                List<String> sudoTargets = new ArrayList<String>();
                if (sender.hasPermission("allium.sudo.multiple") && "*".startsWith(prefix)) sudoTargets.add("*");
                sudoTargets.addAll(runtime.teleportPlayerSuggestions(sender, prefix));
                return sudoTargets;
            case "ptime":
                if (args.length == 1) return filter(Arrays.asList("day", "noon", "night", "midnight", "reset"), prefix);
                if (args.length == 2) return onlinePlayers(prefix);
                return Collections.emptyList();
            case "pweather":
                if (args.length == 1) return filter(Arrays.asList("clear", "rain", "reset"), prefix);
                if (args.length == 2) return onlinePlayers(prefix);
                return Collections.emptyList();
            case "remove":
                return args.length == 1 ? filter(Arrays.asList("drops", "items", "mobs", "monsters", "all"), prefix) : Collections.<String>emptyList();
            case "broadcastworld":
                if (args.length == 1) {
                    List<String> worlds = new ArrayList<String>();
                    for (World w : plugin.getServer().getWorlds()) worlds.add(w.getName());
                    return filter(worlds, prefix);
                }
                return Collections.emptyList();
            default:
                return Collections.emptyList();
        }
    }

    private boolean handleRepair(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can repair items.");
            return true;
        }
        if (!sender.hasPermission("allium.repair")) {
            send(sender, ChatColor.RED + "You do not have permission to use /repair.");
            return true;
        }
        Player player = (Player) sender;
        boolean all = args.length > 0 && args[0].equalsIgnoreCase("all");
        if (all && !sender.hasPermission("allium.repair.all")) {
            send(sender, ChatColor.RED + "You do not have permission to repair all items.");
            return true;
        }
        if (!all) {
            ItemStack hand = player.getInventory().getItemInMainHand();
            if (!LegacyCompat.repairItem(hand)) {
                send(sender, ChatColor.RED + "Held item cannot be repaired or is already at full durability.");
                return true;
            }
            send(sender, ChatColor.GREEN + "Repaired held item.");
            return true;
        }
        int repaired = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (LegacyCompat.repairItem(item)) repaired++;
        }
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            if (LegacyCompat.repairItem(armor)) repaired++;
        }
        if (repaired == 0) {
            send(sender, ChatColor.YELLOW + "No damaged items found to repair.");
        } else {
            send(sender, ChatColor.GREEN + "Repaired " + repaired + " item(s).");
        }
        return true;
    }

    private boolean handleDisposal(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can open disposal.");
            return true;
        }
        if (!sender.hasPermission("allium.disposal")) {
            send(sender, ChatColor.RED + "You do not have permission to use /disposal.");
            return true;
        }
        Inventory inv = Bukkit.createInventory((Player) sender, 36, ChatColor.DARK_RED + "Disposal");
        ((Player) sender).openInventory(inv);
        return true;
    }

    private boolean handleAnvil(CommandSender sender, String[] args) {
        if (args.length == 0 && sender instanceof Player) {
            return handleWorkstation(sender, "allium.anvil", "openAnvil", "Anvil");
        }
        if (args.length != 1) {
            LegacyUsageCards.invalid(sender, "/anvil [player]");
            return true;
        }
        if (!sender.hasPermission("allium.anvil") || !sender.hasPermission("allium.anvil.others")) {
            send(sender, ChatColor.RED + "You do not have permission to open an anvil for another player.");
            return true;
        }
        Player target = runtime.findTeleportPlayer(sender, args[0]);
        if (target == null) {
            send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
            return true;
        }
        if (!LegacyCompat.openWorkstation(target, "openAnvil")) {
            send(sender, ChatColor.YELLOW + "Anvil is not available on this Minecraft version.");
            return true;
        }
        if (!target.equals(sender)) {
            LegacyMessageManager messages = runtime.messageManager();
            if (!messages.isSilentAction()) {
                messages.send(sender, "utility.anvil-opened", "{prefix} &aOpened an anvil for &f{player}&a.",
                        "{player}", target.getName());
            }
            messages.notifyTarget(sender, target, "utility.anvil-notice", "{prefix} &aAn anvil was opened for you.",
                    "{prefix} &f{staff} &aopened an anvil for you.");
        }
        return true;
    }

    private boolean handleWorkstation(CommandSender sender, String perm, String paperMethod, String display) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can open a " + display + ".");
            return true;
        }
        if (!sender.hasPermission(perm)) {
            send(sender, ChatColor.RED + "You do not have permission to open a " + display + ".");
            return true;
        }
        if (!LegacyCompat.openWorkstation((Player) sender, paperMethod)) {
            send(sender, ChatColor.YELLOW + display + " is not available on this Minecraft version.");
        }
        return true;
    }

    private boolean handleRename(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can rename items.");
            return true;
        }
        if (!sender.hasPermission("allium.rename")) {
            send(sender, ChatColor.RED + "You do not have permission to use /rename.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/rename <name>");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item to rename.");
            return true;
        }
        ItemMeta meta = hand.getItemMeta();
        if (meta == null) return true;
        String colored = LegacyCompat.color(joinArgs(args, 0));
        meta.setDisplayName(colored);
        hand.setItemMeta(meta);
        send(sender, ChatColor.GREEN + "Renamed item to " + colored + ChatColor.GREEN + ".");
        return true;
    }

    private boolean handleLore(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can edit item lore.");
            return true;
        }
        if (!sender.hasPermission("allium.lore")) {
            send(sender, ChatColor.RED + "You do not have permission to use /lore.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/lore <add <text>|set <line> <text>|remove <line>|clear>");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item to edit its lore.");
            return true;
        }
        ItemMeta meta = hand.getItemMeta();
        if (meta == null) return true;
        List<String> lore = meta.hasLore() && meta.getLore() != null
                ? new ArrayList<String>(meta.getLore())
                : new ArrayList<String>();
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("clear")) {
            meta.setLore(null);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GREEN + "Cleared item lore.");
            return true;
        }
        if (sub.equals("add") && args.length >= 2) {
            lore.add(LegacyCompat.color(joinArgs(args, 1)));
            meta.setLore(lore);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GREEN + "Added lore line #" + lore.size() + ".");
            return true;
        }
        if (sub.equals("set") && args.length >= 3) {
            int idx;
            try { idx = Integer.parseInt(args[1]) - 1; } catch (NumberFormatException e) { idx = -1; }
            if (idx < 0 || idx > 32) {
                send(sender, ChatColor.RED + "Invalid line number.");
                return true;
            }
            while (lore.size() <= idx) lore.add("");
            lore.set(idx, LegacyCompat.color(joinArgs(args, 2)));
            meta.setLore(lore);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GREEN + "Updated lore line #" + (idx + 1) + ".");
            return true;
        }
        if (sub.equals("remove") && args.length >= 2) {
            int idx;
            try { idx = Integer.parseInt(args[1]) - 1; } catch (NumberFormatException e) { idx = -1; }
            if (idx < 0 || idx >= lore.size()) {
                send(sender, ChatColor.RED + "Line #" + args[1] + " does not exist.");
                return true;
            }
            lore.remove(idx);
            meta.setLore(lore.isEmpty() ? null : lore);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GREEN + "Removed lore line #" + (idx + 1) + ".");
            return true;
        }
        LegacyUsageCards.invalid(sender, "/lore <add <text>|set <line> <text>|remove <line>|clear>");
        return true;
    }

    private boolean handleEnchant(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can enchant items.");
            return true;
        }
        if (!sender.hasPermission("allium.enchant")) {
            send(sender, ChatColor.RED + "You do not have permission to use /enchant.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/enchant <enchantment> [level]");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item to enchant.");
            return true;
        }
        Enchantment ench = LegacyCompat.matchEnchantment(args[0]);
        if (ench == null) {
            send(sender, ChatColor.RED + "Unknown enchantment '" + args[0] + "'.");
            return true;
        }
        int level = 1;
        if (args.length >= 2) {
            try {
                level = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                send(sender, ChatColor.RED + "Level must be an integer.");
                return true;
            }
        }
        if (level <= 0) {
            hand.removeEnchantment(ench);
            send(sender, ChatColor.GREEN + "Removed enchantment " + ench.getName() + ".");
            return true;
        }
        hand.addUnsafeEnchantment(ench, Math.min(255, level));
        send(sender, ChatColor.GREEN + "Applied " + ench.getName() + " " + Math.min(255, level) + ".");
        return true;
    }

    private boolean handleItemFlag(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can edit item flags.");
            return true;
        }
        if (!sender.hasPermission("allium.itemflag")) {
            send(sender, ChatColor.RED + "You do not have permission to use /itemflag.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/itemflag <flag>");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item to toggle an item flag.");
            return true;
        }
        ItemFlag flag;
        try {
            flag = ItemFlag.valueOf(args[0].toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            send(sender, ChatColor.RED + "Unknown item flag '" + args[0] + "'.");
            return true;
        }
        ItemMeta meta = hand.getItemMeta();
        if (meta == null) return true;
        if (meta.hasItemFlag(flag)) {
            meta.removeItemFlags(flag);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GRAY + "Removed flag " + flag.name() + ".");
        } else {
            meta.addItemFlags(flag);
            hand.setItemMeta(meta);
            send(sender, ChatColor.GREEN + "Added flag " + flag.name() + ".");
        }
        return true;
    }

    private boolean handleMore(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /more.");
            return true;
        }
        if (!sender.hasPermission("allium.more")) {
            send(sender, ChatColor.RED + "You do not have permission to use /more.");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item to fill its stack.");
            return true;
        }
        hand.setAmount(Math.max(1, hand.getMaxStackSize()));
        send(sender, ChatColor.GREEN + "Filled stack to " + hand.getAmount() + ".");
        return true;
    }

    @SuppressWarnings("deprecation")
    private boolean handleItemDb(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.itemdb")) {
            send(sender, ChatColor.RED + "You do not have permission to use /itemdb.");
            return true;
        }
        if (args.length > 0) {
            Material m = LegacyCompat.matchMaterial(args[0]);
            if (m == null) {
                send(sender, ChatColor.RED + "Unknown material '" + args[0] + "'.");
                return true;
            }
            send(sender, ChatColor.LIGHT_PURPLE + "Item: " + ChatColor.WHITE + m.name()
                    + ChatColor.GRAY + " (maxStack=" + m.getMaxStackSize() + ", maxDurability=" + m.getMaxDurability() + ")");
            return true;
        }
        if (!(sender instanceof Player)) {
            LegacyUsageCards.invalid(sender, "/itemdb <material>");
            return true;
        }
        ItemStack hand = ((Player) sender).getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Hold an item or pass a material name.");
            return true;
        }
        send(sender, ChatColor.LIGHT_PURPLE + "Item: " + ChatColor.WHITE + hand.getType().name()
                + ChatColor.GRAY + " x" + hand.getAmount() + " (data=" + hand.getDurability() + ", maxStack=" + hand.getMaxStackSize() + ")");
        return true;
    }

    private boolean handleCondense(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can condense items.");
            return true;
        }
        if (!sender.hasPermission("allium.condense")) {
            send(sender, ChatColor.RED + "You do not have permission to use /condense.");
            return true;
        }
        Player p = (Player) sender;
        Map<String, String> recipes = new HashMap<String, String>();
        recipes.put("COAL", "COAL_BLOCK");
        recipes.put("IRON_INGOT", "IRON_BLOCK");
        recipes.put("GOLD_INGOT", "GOLD_BLOCK");
        recipes.put("DIAMOND", "DIAMOND_BLOCK");
        recipes.put("EMERALD", "EMERALD_BLOCK");
        recipes.put("REDSTONE", "REDSTONE_BLOCK");
        recipes.put("WHEAT", "HAY_BLOCK");
        recipes.put("SLIME_BALL", "SLIME_BLOCK");
        recipes.put("GOLD_NUGGET", "GOLD_INGOT");
        recipes.put("IRON_NUGGET", "IRON_INGOT");

        int totalBlocks = 0;
        for (Map.Entry<String, String> entry : recipes.entrySet()) {
            Material src = LegacyCompat.matchMaterial(entry.getKey());
            Material dst = LegacyCompat.matchMaterial(entry.getValue());
            if (src == null || dst == null) continue;
            int count = 0;
            for (ItemStack item : p.getInventory().getStorageContents()) {
                if (item != null && item.getType() == src && !item.hasItemMeta()) {
                    count += item.getAmount();
                }
            }
            int blocks = count / 9;
            if (blocks <= 0) continue;
            int toConsume = blocks * 9;
            ItemStack[] contents = p.getInventory().getStorageContents();
            for (int i = 0; i < contents.length && toConsume > 0; i++) {
                ItemStack item = contents[i];
                if (item != null && item.getType() == src && !item.hasItemMeta()) {
                    int take = Math.min(toConsume, item.getAmount());
                    toConsume -= take;
                    if (item.getAmount() == take) contents[i] = null;
                    else item.setAmount(item.getAmount() - take);
                }
            }
            p.getInventory().setStorageContents(contents);
            Map<Integer, ItemStack> overflow = p.getInventory().addItem(new ItemStack(dst, blocks));
            for (ItemStack drop : overflow.values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), drop);
            }
            totalBlocks += blocks;
        }
        if (totalBlocks == 0) {
            send(sender, ChatColor.YELLOW + "No condensable stacks found.");
        } else {
            send(sender, ChatColor.GREEN + "Condensed items into " + totalBlocks + " block(s)/ingot(s).");
        }
        return true;
    }

    private boolean handleBook(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can unsign books.");
            return true;
        }
        if (!sender.hasPermission("allium.book")) {
            send(sender, ChatColor.RED + "You do not have permission to use /book.");
            return true;
        }
        Player p = (Player) sender;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() != Material.WRITTEN_BOOK) {
            send(sender, ChatColor.RED + "Hold a written book to unlock it for editing.");
            return true;
        }
        Material writable = LegacyCompat.matchMaterial("WRITABLE_BOOK");
        if (writable == null) writable = LegacyCompat.matchMaterial("BOOK_AND_QUILL");
        if (writable == null) return true;
        ItemStack unlocked = new ItemStack(writable, 1);
        if (hand.getItemMeta() instanceof BookMeta && unlocked.getItemMeta() instanceof BookMeta) {
            BookMeta src = (BookMeta) hand.getItemMeta();
            BookMeta dst = (BookMeta) unlocked.getItemMeta();
            dst.setPages(src.getPages());
            unlocked.setItemMeta(dst);
        }
        p.getInventory().setItemInMainHand(unlocked);
        send(sender, ChatColor.GREEN + "Unlocked book for editing.");
        return true;
    }

    @SuppressWarnings("deprecation")
    private boolean handleSkull(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /skull.");
            return true;
        }
        if (!sender.hasPermission("allium.skull")) {
            send(sender, ChatColor.RED + "You do not have permission to use /skull.");
            return true;
        }
        Player p = (Player) sender;
        if (args.length > 2) {
            LegacyUsageCards.invalid(sender, "/skull [owner] [player]");
            return true;
        }
        String ownerName = args.length >= 1 ? args[0] : p.getName();
        Player target = p;
        if (args.length == 2) {
            if (!sender.hasPermission("allium.skull.others")) {
                send(sender, ChatColor.RED + "You do not have permission to give heads to other players.");
                return true;
            }
            target = findOnline(args[1]);
            if (target == null || !p.canSee(target)) {
                send(sender, ChatColor.RED + "Player '" + args[1] + "' is not online.");
                return true;
            }
        }
        LegacyMessageManager messages = runtime.messageManager();
        ItemStack held = target == p ? p.getInventory().getItemInMainHand() : null;
        if (held != null && ("PLAYER_HEAD".equals(held.getType().name())
                || "SKULL_ITEM".equals(held.getType().name()) && held.getDurability() == 3)
                && held.getItemMeta() instanceof SkullMeta) {
            SkullMeta meta = (SkullMeta) held.getItemMeta();
            if (meta.hasOwner() && !sender.hasPermission("allium.skull.modify")) {
                messages.send(sender, "utility.skull-modify-denied", "{prefix} &cYou don't have permission to change this head's owner.");
                return true;
            }
            LegacyCompat.setPlayerHeadOwner(meta, ownerName, plugin.getServer().getOfflinePlayer(ownerName));
            held.setItemMeta(meta);
            p.getInventory().setItemInMainHand(held);
            messages.send(sender, "utility.skull-changed", "{prefix} &aSet your held head's owner to &f{owner}&a.", "{owner}", ownerName);
            return true;
        }
        if (!sender.hasPermission("allium.skull.spawn")) {
            messages.send(sender, "utility.skull-spawn-denied", "{prefix} &cYou don't have permission to create a new head.");
            return true;
        }
        OfflinePlayer op = plugin.getServer().getOfflinePlayer(ownerName);
        ItemStack head = LegacyCompat.createPlayerHead(ownerName, op);
        Map<Integer, ItemStack> overflow = target.getInventory().addItem(head);
        for (ItemStack drop : overflow.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), drop);
        }
        messages.send(sender, "utility.skull-given", "{prefix} &aGave &f{owner}&a's head to &f{player}&a.",
                "{owner}", ownerName, "{player}", target.getName());
        return true;
    }

    private boolean handleGive(CommandSender sender, String[] args, boolean selfOnly) {
        String perm = selfOnly ? "allium.i" : "allium.give";
        if (!sender.hasPermission(perm)) {
            send(sender, ChatColor.RED + "You do not have permission to use this command.");
            return true;
        }
        Player target;
        String matRaw;
        int amount = 1;
        if (selfOnly) {
            if (!(sender instanceof Player)) {
                send(sender, ChatColor.RED + "Only players can use /i.");
                return true;
            }
            if (args.length < 1) {
                LegacyUsageCards.invalid(sender, "/i <material> [amount]");
                return true;
            }
            target = (Player) sender;
            matRaw = args[0];
            if (args.length >= 2) {
                try { amount = Math.max(1, Math.min(2304, Integer.parseInt(args[1]))); } catch (NumberFormatException ignored) {}
            }
        } else {
            if (args.length < 2) {
                LegacyUsageCards.invalid(sender, "/give <player> <material> [amount]");
                return true;
            }
            target = findOnline(args[0]);
            if (target == null) {
                send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
                return true;
            }
            matRaw = args[1];
            if (args.length >= 3) {
                try { amount = Math.max(1, Math.min(2304, Integer.parseInt(args[2]))); } catch (NumberFormatException ignored) {}
            }
        }
        Material mat = LegacyCompat.matchMaterial(matRaw);
        if (mat == null || mat == Material.AIR) {
            send(sender, ChatColor.RED + "Unknown item '" + matRaw + "'.");
            return true;
        }
        int remaining = amount;
        int maxStack = Math.max(1, mat.getMaxStackSize());
        while (remaining > 0) {
            int batch = Math.min(remaining, maxStack);
            remaining -= batch;
            Map<Integer, ItemStack> overflow = target.getInventory().addItem(new ItemStack(mat, batch));
            for (ItemStack drop : overflow.values()) {
                target.getWorld().dropItemNaturally(target.getLocation(), drop);
            }
        }
        send(sender, ChatColor.GREEN + "Gave " + amount + "x " + mat.name() + " to " + target.getName() + ".");
        return true;
    }

    private boolean handleExt(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.ext")) {
            send(sender, ChatColor.RED + "You do not have permission to use /ext.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.ext.others", "/ext <player>");
        if (target == null) return true;
        target.setFireTicks(0);
        send(sender, ChatColor.GREEN + "Extinguished " + (target.equals(sender) ? "yourself." : target.getName() + "."));
        return true;
    }

    private boolean handleBurn(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.burn")) {
            send(sender, ChatColor.RED + "You do not have permission to use /burn.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/burn <player> [seconds]");
            return true;
        }
        Player target = findOnline(args[0]);
        if (target == null) {
            send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
            return true;
        }
        int seconds = 10;
        if (args.length >= 2) {
            try { seconds = Math.max(1, Math.min(300, Integer.parseInt(args[1]))); } catch (NumberFormatException ignored) {}
        }
        target.setFireTicks(seconds * 20);
        send(sender, ChatColor.GREEN + "Set " + target.getName() + " on fire for " + seconds + "s.");
        if (!target.equals(sender)) {
            runtime.messageManager().notifyTarget(sender, target, "utility.burn-notice",
                    "{prefix} &cYou were set on fire for &f{seconds}s&c.",
                    "{prefix} &f{staff} &cset you on fire for &f{seconds}s&c.",
                    "{seconds}", Integer.toString(seconds));
        }
        return true;
    }

    private boolean handleSmite(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.smite")) {
            send(sender, ChatColor.RED + "You do not have permission to use /smite.");
            return true;
        }
        if (args.length >= 1) {
            Player target = findOnline(args[0]);
            if (target == null) {
                send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
                return true;
            }
            target.getWorld().strikeLightning(target.getLocation());
            send(sender, ChatColor.GREEN + "Smote " + target.getName() + ".");
            return true;
        }
        if (!(sender instanceof Player)) {
            LegacyUsageCards.invalid(sender, "/smite <player>");
            return true;
        }
        Player p = (Player) sender;
        Block b = p.getTargetBlock((Set<Material>) null, 120);
        if (b != null) {
            p.getWorld().strikeLightning(b.getLocation());
        }
        return true;
    }

    private boolean handleNightVision(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.nv")) {
            send(sender, ChatColor.RED + "You do not have permission to use /nv.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.nv.others", "/nv <player>");
        if (target == null) return true;
        if (target.hasPotionEffect(PotionEffectType.NIGHT_VISION)) {
            target.removePotionEffect(PotionEffectType.NIGHT_VISION);
            nightVisionNotice(sender, target, false);
        } else {
            target.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 20 * 60 * 60 * 24, 0, false, false));
            nightVisionNotice(sender, target, true);
        }
        if (!target.equals(sender)) {
            send(sender, ChatColor.GREEN + "Toggled night vision for " + target.getName() + ".");
        }
        return true;
    }

    private boolean handleGlow(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.glow")) {
            send(sender, ChatColor.RED + "You do not have permission to use /glow.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.glow.others", "/glow <player>");
        if (target == null) return true;
        boolean next = !target.isGlowing();
        target.setGlowing(next);
        if (runtime.messageManager().tells(sender, target)) send(target, ChatColor.GREEN + "Glow " + (next ? "enabled." : "disabled."));
        if (!target.equals(sender)) {
            send(sender, ChatColor.GREEN + "Glow " + (next ? "enabled" : "disabled") + " for " + target.getName() + ".");
        }
        return true;
    }

    private boolean handlePvp(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.pvp")) {
            send(sender, ChatColor.RED + "You do not have permission to use /pvp.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.pvp.others", "/pvp <player>");
        if (target == null) return true;
        if (pvpDisabled.remove(target.getUniqueId())) {
            send(target, ChatColor.GREEN + "PvP enabled.");
        } else {
            pvpDisabled.add(target.getUniqueId());
            send(target, ChatColor.GRAY + "PvP disabled.");
        }
        if (!target.equals(sender)) {
            send(sender, ChatColor.GREEN + "Toggled PvP for " + target.getName() + ".");
        }
        return true;
    }

    private boolean handleRest(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.rest")) {
            send(sender, ChatColor.RED + "You do not have permission to use /rest.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.rest.others", "/rest <player>");
        if (target == null) return true;
        if (LegacyCompat.resetRestStatistic(target)) {
            runtime.messageManager().notifyTarget(sender, target, "utility.rest.self", "{prefix} &aYou feel rested.",
                    "{prefix} &aYou feel rested, thanks to &f{staff}&a.");
            if (!target.equals(sender)) send(sender, ChatColor.GREEN + "Reset rest timer for " + target.getName() + ".");
        } else {
            send(sender, ChatColor.YELLOW + "Phantom insomnia tracking was introduced in Minecraft 1.13.");
        }
        return true;
    }

    /**
     * {@code /sudo <player|*> <command|c:message>}, as in Essentials: the player runs the command as if they
     * had typed it, with their own permissions, or with {@code c:} says the message in chat. {@code *}
     * needs allium.sudo.multiple; a player holding allium.sudo.exempt can be sudoed only from the console.
     */
    private boolean handleSudo(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.sudo")) {
            send(sender, ChatColor.RED + "You do not have permission to use /sudo.");
            return true;
        }
        if (args.length < 2) {
            LegacyUsageCards.invalid(sender, "/sudo <player> <command|c:message>");
            return true;
        }
        StringBuilder joined = new StringBuilder();
        for (int i = 1; i < args.length; i++) joined.append(i > 1 ? " " : "").append(args[i]);
        String line = joined.toString().trim();
        boolean chat = line.regionMatches(true, 0, "c:", 0, 2);
        String text = chat ? line.substring(2).trim() : line.replaceFirst("^/+", "").trim();
        if (text.isEmpty()) {
            LegacyUsageCards.invalid(sender, "/sudo <player> <command|c:message>");
            return true;
        }
        List<Player> targets = new ArrayList<Player>();
        if (args[0].equals("*") || args[0].equals("**")) {
            if (!sender.hasPermission("allium.sudo.multiple")) {
                send(sender, ChatColor.RED + "You do not have permission to sudo everyone.");
                return true;
            }
            for (Player online : new ArrayList<Player>(plugin.getServer().getOnlinePlayers())) {
                if (!online.equals(sender) && runtime.findTeleportPlayer(sender, online.getName()) != null) targets.add(online);
            }
            if (targets.isEmpty()) {
                runtime.messageManager().send(sender, "sudo.none", "{prefix} &7No other players are online.");
                return true;
            }
        } else {
            Player target = runtime.findTeleportPlayer(sender, args[0]);
            if (target == null) {
                send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
                return true;
            }
            if (target.equals(sender)) {
                runtime.messageManager().send(sender, "sudo.self", "{prefix} &cYou can't sudo yourself; run it yourself instead.");
                return true;
            }
            targets.add(target);
        }
        List<String> sudoed = new ArrayList<String>();
        for (Player target : targets) {
            if (sender instanceof Player && target.hasPermission("allium.sudo.exempt")) {
                runtime.messageManager().send(sender, "sudo.exempt", "{prefix} &cYou cannot sudo &f{player}&c.", "{player}", target.getName());
                continue;
            }
            sudoed.add(target.getName());
            target.chat(chat ? text : "/" + text);
            plugin.getLogger().info("Sudo audit actor=" + sender.getName() + " target=" + target.getName()
                    + (chat ? " chat=" : " command=/") + text);
        }
        if (sudoed.isEmpty()) return true;
        String names = String.join(", ", sudoed);
        if (chat) {
            runtime.messageManager().send(sender, "sudo.chat", "{prefix} &6Forcing &f{player} &6to say: &f{message}",
                    "{player}", names, "{message}", text);
        } else {
            runtime.messageManager().send(sender, "sudo.run", "{prefix} &6Forcing &f{player} &6to run: &f/{command}",
                    "{player}", names, "{command}", text);
        }
        return true;
    }

    private void nightVisionNotice(CommandSender sender, Player target, boolean on) {
        runtime.messageManager().notifyTarget(sender, target, "utility.nv-toggle", "{prefix} &fNight vision {state} &ffor &d{player}&f.",
                "{prefix} &fNight vision {state} &fby &d{staff}&f.", "{state}", on ? "&aenabled" : "&cdisabled",
                "{player}", target.getName());
    }

    /** {@code /ice [player]}: the powder-snow frost overlay, from Minecraft 1.17. */
    private boolean handleIce(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.ice")) {
            send(sender, ChatColor.RED + "You do not have permission to use /ice.");
            return true;
        }
        Player target = resolveSelfOrOther(sender, args, "allium.ice.others", "/ice <player>");
        if (target == null) return true;
        if (!LegacyCompat.freeze(target)) {
            send(sender, ChatColor.YELLOW + "Freezing was introduced in Minecraft 1.17.");
            return true;
        }
        runtime.messageManager().notifyTarget(sender, target, "utility.ice.self", "{prefix} &bYou feel a sudden chill.",
                "{prefix} &bYou feel a sudden chill, sent by &f{staff}&b.");
        if (!target.equals(sender)) {
            runtime.messageManager().send(sender, "utility.ice.other", "{prefix} &bApplied frost to &f{player}&b.", "{player}", target.getName());
        }
        return true;
    }

    private boolean handleCompass(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /compass.");
            return true;
        }
        if (!sender.hasPermission("allium.compass")) {
            send(sender, ChatColor.RED + "You do not have permission to use /compass.");
            return true;
        }
        float yaw = (((Player) sender).getLocation().getYaw() % 360f + 360f) % 360f;
        String[] dirs = {"South", "Southwest", "West", "Northwest", "North", "Northeast", "East", "Southeast"};
        String dir = dirs[Math.round(yaw / 45f) % 8];
        send(sender, ChatColor.LIGHT_PURPLE + "Facing: " + ChatColor.WHITE + dir + ChatColor.GRAY + " (" + Math.round(yaw) + " deg)");
        return true;
    }

    private boolean handlePlayerTime(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.ptime")) {
            send(sender, ChatColor.RED + "You do not have permission to use /ptime.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/ptime <day|noon|night|midnight|ticks|reset> [player]");
            return true;
        }
        Player target = args.length >= 2 ? findOnline(args[1]) : (sender instanceof Player ? (Player) sender : null);
        if (target == null) {
            send(sender, ChatColor.RED + "Player not found.");
            return true;
        }
        String raw = args[0].toLowerCase(Locale.ROOT);
        if (raw.equals("reset")) {
            target.resetPlayerTime();
            send(sender, ChatColor.GREEN + "Reset player time for " + target.getName() + ".");
            return true;
        }
        long ticks;
        switch (raw) {
            case "day": ticks = 1000L; break;
            case "noon": ticks = 6000L; break;
            case "night": ticks = 13000L; break;
            case "midnight": ticks = 18000L; break;
            default:
                try { ticks = Long.parseLong(raw); } catch (NumberFormatException e) {
                    send(sender, ChatColor.RED + "Invalid time '" + args[0] + "'.");
                    return true;
                }
        }
        target.setPlayerTime(ticks, false);
        send(sender, ChatColor.GREEN + "Set " + target.getName() + "'s personal time to " + raw + ".");
        return true;
    }

    private boolean handlePlayerWeather(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.pweather")) {
            send(sender, ChatColor.RED + "You do not have permission to use /pweather.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/pweather <clear|rain|reset> [player]");
            return true;
        }
        Player target = args.length >= 2 ? findOnline(args[1]) : (sender instanceof Player ? (Player) sender : null);
        if (target == null) {
            send(sender, ChatColor.RED + "Player not found.");
            return true;
        }
        String raw = args[0].toLowerCase(Locale.ROOT);
        if (raw.equals("reset")) {
            target.resetPlayerWeather();
            send(sender, ChatColor.GREEN + "Reset player weather for " + target.getName() + ".");
            return true;
        }
        if (raw.equals("clear") || raw.equals("sun")) {
            target.setPlayerWeather(WeatherType.CLEAR);
        } else if (raw.equals("rain") || raw.equals("storm") || raw.equals("downfall")) {
            target.setPlayerWeather(WeatherType.DOWNFALL);
        } else {
            LegacyUsageCards.invalid(sender, "/pweather <clear|rain|reset> [player]");
            return true;
        }
        send(sender, ChatColor.GREEN + "Set " + target.getName() + "'s personal weather to " + raw + ".");
        return true;
    }

    private boolean handleBreak(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /break.");
            return true;
        }
        if (!sender.hasPermission("allium.break")) {
            send(sender, ChatColor.RED + "You do not have permission to use /break.");
            return true;
        }
        Block b = ((Player) sender).getTargetBlock((Set<Material>) null, 20);
        if (b == null || b.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Look at a block within 20 blocks.");
            return true;
        }
        if (b.getType() == Material.BEDROCK && !sender.hasPermission("allium.break.bedrock")) {
            send(sender, ChatColor.RED + "You cannot break bedrock.");
            return true;
        }
        b.setType(Material.AIR);
        send(sender, ChatColor.GREEN + "Broke target block.");
        return true;
    }

    private boolean handleSpawner(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /spawner.");
            return true;
        }
        if (!sender.hasPermission("allium.spawner")) {
            send(sender, ChatColor.RED + "You do not have permission to use /spawner.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/spawner <mobType>");
            return true;
        }
        EntityType type;
        try {
            type = EntityType.valueOf(args[0].toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            send(sender, ChatColor.RED + "Unknown entity type '" + args[0] + "'.");
            return true;
        }
        Block b = ((Player) sender).getTargetBlock((Set<Material>) null, 20);
        if (b == null || !(b.getState() instanceof CreatureSpawner)) {
            send(sender, ChatColor.RED + "Look at a mob spawner.");
            return true;
        }
        CreatureSpawner spawner = (CreatureSpawner) b.getState();
        spawner.setSpawnedType(type);
        spawner.update();
        send(sender, ChatColor.GREEN + "Changed spawner to " + type.name() + ".");
        return true;
    }

    private boolean handleTree(CommandSender sender, String[] args, boolean big) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can grow trees.");
            return true;
        }
        if (!sender.hasPermission(big ? "allium.bigtree" : "allium.tree")) {
            send(sender, ChatColor.RED + "You do not have permission to use this command.");
            return true;
        }
        TreeType type = big ? TreeType.BIG_TREE : TreeType.TREE;
        if (!big && args.length >= 1) {
            try {
                type = TreeType.valueOf(args[0].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                send(sender, ChatColor.RED + "Unknown tree type '" + args[0] + "'.");
                return true;
            }
        }
        Block b = ((Player) sender).getTargetBlock((Set<Material>) null, 30);
        if (b == null || b.getType() == Material.AIR) {
            send(sender, ChatColor.RED + "Look at a ground block.");
            return true;
        }
        boolean grew = b.getWorld().generateTree(b.getLocation().add(0, 1, 0), type);
        send(sender, grew ? ChatColor.GREEN + "Grew " + type.name() + "." : ChatColor.RED + "Could not generate a tree there.");
        return true;
    }

    private boolean handleRemove(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /remove.");
            return true;
        }
        if (!sender.hasPermission("allium.remove")) {
            send(sender, ChatColor.RED + "You do not have permission to use /remove.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/remove <drops|mobs|monsters|all> [radius]");
            return true;
        }
        Player p = (Player) sender;
        String mode = args[0].toLowerCase(Locale.ROOT);
        double radius = 50.0;
        if (args.length >= 2) {
            try { radius = Math.max(1.0, Math.min(500.0, Double.parseDouble(args[1]))); } catch (NumberFormatException ignored) {}
        }
        int removed = 0;
        for (Entity e : p.getNearbyEntities(radius, radius, radius)) {
            if (e instanceof Player) continue;
            boolean match = false;
            if (mode.equals("drops") || mode.equals("items")) match = e instanceof Item;
            else if (mode.equals("monsters")) match = e instanceof Monster;
            else if (mode.equals("mobs")) match = e instanceof LivingEntity;
            else if (mode.equals("all")) match = true;
            if (match) {
                e.remove();
                removed++;
            }
        }
        send(sender, ChatColor.GREEN + "Removed " + removed + " entity/entities within " + Math.round(radius) + "m.");
        return true;
    }

    private boolean handleSpawnMob(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can spawn mobs.");
            return true;
        }
        if (!sender.hasPermission("allium.spawnmob")) {
            send(sender, ChatColor.RED + "You do not have permission to use /spawnmob.");
            return true;
        }
        if (args.length < 1) {
            LegacyUsageCards.invalid(sender, "/spawnmob <mob> [amount]");
            return true;
        }
        EntityType type;
        try {
            type = EntityType.valueOf(args[0].toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            send(sender, ChatColor.RED + "Unknown mob '" + args[0] + "'.");
            return true;
        }
        int amount = 1;
        if (args.length >= 2) {
            try { amount = Math.max(1, Math.min(50, Integer.parseInt(args[1]))); } catch (NumberFormatException ignored) {}
        }
        Player p = (Player) sender;
        Block target = p.getTargetBlock((Set<Material>) null, 50);
        Location spawnAt = target != null && target.getType() != Material.AIR
                ? target.getLocation().add(0.5, 1.0, 0.5)
                : p.getLocation();
        for (int i = 0; i < amount; i++) {
            spawnAt.getWorld().spawnEntity(spawnAt, type);
        }
        send(sender, ChatColor.GREEN + "Spawned " + amount + "x " + type.name() + ".");
        return true;
    }

    private boolean handleGc(CommandSender sender) {
        if (!sender.hasPermission("allium.gc")) {
            send(sender, ChatColor.RED + "You do not have permission to use /gc.");
            return true;
        }
        Runtime rt = Runtime.getRuntime();
        long maxMb = rt.maxMemory() / (1024L * 1024L);
        long allocMb = rt.totalMemory() / (1024L * 1024L);
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        double[] tps = LegacyCompat.recentTps(plugin.getServer());
        String tpsText = tps != null && tps.length > 0
                ? String.format(Locale.US, "%.2f", Math.min(20.0, tps[0]))
                : "N/A";
        send(sender, ChatColor.LIGHT_PURPLE + "Server Status: " + ChatColor.GRAY + "Uptime "
                + ChatColor.WHITE + LegacyCompat.formatDuration(uptimeMs) + ChatColor.GRAY + ", TPS: " + ChatColor.GREEN + tpsText);
        send(sender, ChatColor.GRAY + "Memory: " + ChatColor.WHITE + usedMb + " MB used / " + allocMb + " MB alloc / " + maxMb + " MB max");
        int totalChunks = 0;
        int totalEntities = 0;
        for (World w : plugin.getServer().getWorlds()) {
            totalChunks += w.getLoadedChunks().length;
            totalEntities += w.getEntities().size();
        }
        send(sender, ChatColor.GRAY + "Players: " + ChatColor.WHITE + plugin.getServer().getOnlinePlayers().size()
                + "/" + plugin.getServer().getMaxPlayers()
                + ChatColor.GRAY + " | Worlds: " + ChatColor.WHITE + plugin.getServer().getWorlds().size()
                + ChatColor.GRAY + " | Chunks: " + ChatColor.WHITE + totalChunks
                + ChatColor.GRAY + " | Entities: " + ChatColor.WHITE + totalEntities);
        return true;
    }

    private boolean handleBroadcastWorld(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.broadcastworld")) {
            send(sender, ChatColor.RED + "You do not have permission to use /broadcastworld.");
            return true;
        }
        if (args.length < 2) {
            LegacyUsageCards.invalid(sender, "/broadcastworld <world> <message>");
            return true;
        }
        World w = plugin.getServer().getWorld(args[0]);
        if (w == null) {
            send(sender, ChatColor.RED + "Unknown world '" + args[0] + "'.");
            return true;
        }
        String formatted = ChatColor.LIGHT_PURPLE + "[Broadcast] " + ChatColor.WHITE + LegacyCompat.color(joinArgs(args, 1));
        for (Player p : w.getPlayers()) {
            p.sendMessage(formatted);
        }
        send(sender, ChatColor.GREEN + "Broadcast sent to world '" + w.getName() + "'.");
        return true;
    }

    private boolean handleHelp(CommandSender sender, String[] args) {
        sender.sendMessage(ChatColor.LIGHT_PURPLE + "Allium Legacy Compatibility Commands:");
        sender.sendMessage(ChatColor.GRAY + "Travel: " + ChatColor.WHITE + "/sethome /home /delhome /renamehome /homes /bed /warp /warps /spawn /back /tpa /tpahere /tpaccept /tpdeny /tptoggle /tpauto /tp /tphere /tpo /tpall /tppos /top /bottom /jump /world /rtp");
        sender.sendMessage(ChatColor.GRAY + "Economy & Kits: " + ChatColor.WHITE + "/balance /pay /paytoggle /eco /baltop /worth /setworth /sell /kit /kits /createkit /delkit /showkit /kitreset");
        sender.sendMessage(ChatColor.GRAY + "Moderation: " + ChatColor.WHITE + "/vanish /mute /unmute /mutes /kick /kickall /ban /tempban /unban /banlist /ipban /freeze /jail /unjail /jails /warn /notes /invsee /helpop /report /socialspy /commandspy /clearchat");
        sender.sendMessage(ChatColor.GRAY + "Player & Utility: " + ChatColor.WHITE + "/msg /reply /ignore /mail /nick /realname /list /seen /whois /near /playtime /afk /heal /feed /fly /god /gm /speed /repair /disposal /workbench /anvil /enderchest /rename /lore /enchant /give /xp /nv /glow /pvp /gc /time /weather");
        return true;
    }

    private boolean handleFireball(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can launch fireballs.");
            return true;
        }
        if (!sender.hasPermission("allium.fireball")) {
            send(sender, ChatColor.RED + "You do not have permission to use /fireball.");
            return true;
        }
        Player p = (Player) sender;
        p.launchProjectile(Fireball.class);
        return true;
    }

    private boolean handleAntioch(CommandSender sender) {
        if (!(sender instanceof Player)) {
            send(sender, ChatColor.RED + "Only players can use /antioch.");
            return true;
        }
        if (!sender.hasPermission("allium.antioch")) {
            send(sender, ChatColor.RED + "You do not have permission to use /antioch.");
            return true;
        }
        Player p = (Player) sender;
        Block b = p.getTargetBlock((Set<Material>) null, 50);
        Location at = b != null && b.getType() != Material.AIR ? b.getLocation().add(0.5, 1.0, 0.5) : p.getLocation();
        at.getWorld().spawn(at, TNTPrimed.class);
        return true;
    }

    private boolean handleExplode(CommandSender sender, String[] args) {
        if (!sender.hasPermission("allium.explode")) {
            send(sender, ChatColor.RED + "You do not have permission to use /explode.");
            return true;
        }
        Player target = args.length >= 1 ? findOnline(args[0]) : (sender instanceof Player ? (Player) sender : null);
        if (target == null) {
            LegacyUsageCards.invalid(sender, "/explode <player> [power]");
            return true;
        }
        float power = 4.0f;
        if (args.length >= 2) {
            try { power = Math.max(0.5f, Math.min(12.0f, Float.parseFloat(args[1]))); } catch (NumberFormatException ignored) {}
        }
        target.getWorld().createExplosion(target.getLocation(), power, false);
        return true;
    }

    private Player resolveSelfOrOther(CommandSender sender, String[] args, String otherPerm, String usage) {
        if (args.length >= 1) {
            if (!sender.hasPermission(otherPerm)) {
                send(sender, ChatColor.RED + "You do not have permission to target other players.");
                return null;
            }
            Player target = findOnline(args[0]);
            if (target == null) {
                send(sender, ChatColor.RED + "Player '" + args[0] + "' is not online.");
                return null;
            }
            return target;
        }
        if (sender instanceof Player) return (Player) sender;
        LegacyUsageCards.invalid(sender, "" + usage);
        return null;
    }

    private Player findOnline(String name) {
        Player p = plugin.getServer().getPlayerExact(name);
        return p != null ? p : plugin.getServer().getPlayer(name);
    }

    private List<String> onlinePlayers(String prefix) {
        List<String> out = new ArrayList<String>();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (p.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) out.add(p.getName());
        }
        Collections.sort(out);
        return out;
    }

    private static List<String> filter(List<String> candidates, String prefix) {
        List<String> out = new ArrayList<String>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(prefix)) out.add(c);
        }
        return out;
    }

    private static String joinArgs(String[] args, int start) {
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < args.length; i++) {
            if (i > start) sb.append(' ');
            sb.append(args[i]);
        }
        return sb.toString();
    }
}
