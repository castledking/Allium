package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.items.GiveCommand;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.item.delivery.ItemDeliveryService;
import codes.castled.allium.item.delivery.OverflowPolicy;
import codes.castled.allium.item.delivery.SkullFallback;
import codes.castled.allium.item.library.ComponentAdapter;
import codes.castled.allium.item.library.ItemLibrary;
import codes.castled.allium.item.library.ServerVersion;
import codes.castled.allium.item.library.SkullProfiles;
import codes.castled.allium.item.spec.GiveItemPolicy;
import codes.castled.allium.item.spec.ItemSpecParser;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionEffectType;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Item library and the M1 {@code /give} harness: {@code items.give} settings, the skull profile
 * cache, raw component handling for this server version, and delivery.
 */
public final class ItemsModule extends AbstractModule {

    private codes.castled.allium.item.library.LegacyItemDatabase database;
    public java.util.List<String> complete(String prefix){
        if(database==null)return java.util.List.of();
        // A comma batch completes its last entry: "stick,gsh" offers "stick,gshovel".
        int comma=prefix.lastIndexOf(',');
        if(comma>=0){
            String head=prefix.substring(0,comma+1),tail=prefix.substring(comma+1);
            // Nothing to offer while the entry's own amount ("diamond:2") is being typed.
            if(tail.contains(";")||tail.matches(".+:[0-9]+"))return java.util.List.of();
            return database.complete(tail.toLowerCase(java.util.Locale.ROOT),plugin.getItemService().completionIds()).stream().map(v->head+v).toList();
        }
        int semicolon=prefix.lastIndexOf(';');
        if (semicolon >= 0) {
            int firstSemicolon = prefix.indexOf(';');
            var custom = plugin.getItemService().variantNames(prefix.substring(0, firstSemicolon).toLowerCase(Locale.ROOT));
            if (!custom.isEmpty() && semicolon == firstSemicolon) {
                String head = prefix.substring(0, semicolon + 1);
                String suffix = prefix.substring(semicolon + 1).toLowerCase(Locale.ROOT);
                return custom.stream().filter(name -> name.startsWith(suffix)).sorted().map(name -> head + name).toList();
            }
            Material carrier = Material.matchMaterial(prefix.substring(0, firstSemicolon));
            if (carrier != null && switch (carrier) {
                case POTION, SPLASH_POTION, LINGERING_POTION, TIPPED_ARROW, SPAWNER -> true;
                default -> false;
            }) {
                if (semicolon != firstSemicolon) return List.of();
                String head = prefix.substring(0, semicolon + 1);
                String suffix = prefix.substring(semicolon + 1).toLowerCase(Locale.ROOT);
                return variants(carrier).filter(name -> name.startsWith(suffix))
                        .distinct().sorted().map(name -> head + name).toList();
            }
        }
        if(semicolon>=0){String base=prefix.substring(0,prefix.indexOf(';'));String alias=database.lookup(base);if(alias!=null)base=alias.split(";",2)[0];var material=org.bukkit.Material.matchMaterial(base);if(material==null||!material.isItem())return java.util.List.of();var used=new java.util.ArrayList<org.bukkit.enchantments.Enchantment>();for(String part:prefix.substring(0,semicolon).split(";")){int colon=part.lastIndexOf(':');if(colon>0)codes.castled.allium.item.library.EnchantmentAdapter.find(part.substring(0,colon)).ifPresent(used::add);}String head=prefix.substring(0,semicolon+1);return codes.castled.allium.item.library.EnchantCompletions.names(new org.bukkit.inventory.ItemStack(material),prefix.substring(semicolon+1).toLowerCase(java.util.Locale.ROOT),used).stream().map(key->head+key+":").toList();}
        return database.complete(prefix.toLowerCase(java.util.Locale.ROOT),plugin.getItemService().completionIds());
    }
    private static Stream<String> variants(Material carrier) {
        if (carrier == Material.SPAWNER) {
            return Arrays.stream(EntityType.values())
                    .filter(type -> type.isSpawnable() && type.isAlive())
                    .map(type -> type.name().toLowerCase(Locale.ROOT));
        }
        return Stream.concat(Arrays.stream(PotionEffectType.values())
                        .map(type -> type.getKey().getKey()), Stream.of("turtle_master"));
    }

    public java.util.List<String> itemShortNames(org.bukkit.Material material) {
        return database.shortNames(material);
    }

    public String itemAlias(String reference) {
        return database == null ? null : database.lookup(reference);
    }

    public void reloadDatabase(){try{var next=codes.castled.allium.item.library.LegacyItemDatabase.load(plugin);database=next;if(library!=null)library.database(next);}catch(Exception failure){plugin.logger().warning("Item database reload refused; kept previous aliases: "+failure.getClass().getSimpleName());}}
    private SkullProfiles skulls;
    private ItemLibrary library;
    private ItemDeliveryService delivery;
    private codes.castled.allium.item.AnvilColorListener anvilColors;
    private Runnable unregisterNightCoreBridge;
    private static final String NIGHTCORE_BRIDGE = "codes.castled.allium.item.provider.nightcore.NightCoreItemBridge";
    private volatile OverflowPolicy overflow = OverflowPolicy.DROP;
    private volatile SkullFallback skullFallback = SkullFallback.UNTEXTURED;
    private volatile ItemSpecParser parser = new ItemSpecParser(false);
    private volatile GiveItemPolicy itemPolicy = GiveItemPolicy.allowAll();

    public ItemsModule(PluginStart plugin) {
        super(plugin);
    }

    @Override
    public String getName() {
        return "items";
    }

    @Override
    public void onEnable() {
        anvilColors = new codes.castled.allium.item.AnvilColorListener();
        plugin.getServer().getPluginManager().registerEvents(anvilColors, PluginStart.bukkitPlugin(plugin));
        ConfigurationSection give = plugin.getConfig().getConfigurationSection("items.give");
        String rawPolicy = give == null ? "drop" : give.getString("overflow", "drop");
        overflow = OverflowPolicy.fromConfig(rawPolicy).orElseGet(() -> {
            plugin.logger().warning("items.give.overflow must be drop, refuse or partial; using drop");
            return OverflowPolicy.DROP;
        });
        String rawFallback = give == null ? "untextured" : give.getString("skull-timeout-fallback", "untextured");
        skullFallback = SkullFallback.fromConfig(rawFallback).orElseGet(() -> {
            plugin.logger().warning("items.give.skull-timeout-fallback must be untextured or refuse; using untextured");
            return SkullFallback.UNTEXTURED;
        });
        int perMinute = give == null ? 30 : give.getInt("skull.max-lookups-per-minute", 30);
        boolean legacy = give != null && give.getBoolean("legacy-semicolon-syntax", false);
        var items = plugin.getItemService();
        parser = new ItemSpecParser(legacy, reference -> !items.variantNames(reference).isEmpty(), items::hasAddonItemNamespace);
        try {
            itemPolicy = readItemPolicy(plugin.getConfig());
        } catch (IllegalArgumentException invalid) {
            plugin.logger().warning("Invalid items.give.policy configuration (" + invalid.getMessage() + "); using default allow-all policy.");
            itemPolicy = GiveItemPolicy.allowAll();
        }
        long timeout = give == null ? 3000L : Math.max(100L, give.getLong("skull.lookup-timeout-millis", 3000L));
        long ttl = give == null ? 3_600_000L : Math.max(0L, give.getLong("skull.cache-minutes", 60L) * 60_000L);
        int size = give == null ? 256 : Math.max(1, give.getInt("skull.cache-size", 256));
        skulls = new SkullProfiles(name -> Bukkit.getPlayerExact(name), Bukkit::createPlayerProfile,
                name -> Bukkit.createPlayerProfile(name).update(), timeout, ttl, size, System::currentTimeMillis, perMinute,
                profile -> profile.getTextures() != null && profile.getTextures().getSkin() != null,
                plugin.getScheduler().boundedPool(SkullProfiles.POOL_NAME, SkullProfiles.POOL_THREADS, SkullProfiles.POOL_QUEUE));
        ServerVersion version = ServerVersion.parse(Bukkit.getBukkitVersion());
        library = new ItemLibrary(plugin.getItemService(), new ComponentAdapter(version, Bukkit.getItemFactory()), skulls);
        try{database=codes.castled.allium.item.library.LegacyItemDatabase.load(plugin);library.database(database);}catch(java.io.IOException|org.bukkit.configuration.InvalidConfigurationException invalid){throw new IllegalStateException("Item database unavailable",invalid);}
        reloadDatabase();
        delivery = new ItemDeliveryService(
                ItemDeliveryService.targetThread(plugin, plugin.getScheduler()),
                Bukkit::getPlayer, Bukkit.getPluginManager(), () -> skullFallback);
        GiveCommand giveCommand = new GiveCommand(plugin, () -> parser, library, delivery, () -> overflow, () -> itemPolicy);
        String route = registerGive(giveCommand);
        plugin.getCommandManager().register(new codes.castled.allium.command.items.ItemSelfCommand(plugin, giveCommand));
        registerNightCoreBridge();
        plugin.logger().info("Item library enabled: /give harness (" + route + "), overflow " + overflow.configName() + ", skull fallback "
                + skullFallback.configName() + ", raw item data as "
                + (version.hasDataComponents() ? "[...] components" : "{...} NBT") + " (server " + version + ").");
    }

    private void registerNightCoreBridge() {
        try {
            Class.forName("su.nightexpress.nightcore.integration.item.ItemBridge");
            Object result = Class.forName(NIGHTCORE_BRIDGE)
                    .getMethod("register", codes.castled.allium.item.ItemService.class,
                            java.util.function.Consumer.class, java.util.function.Consumer.class)
                    .invoke(null, plugin.getItemService(),
                            (java.util.function.Consumer<String>) plugin.logger()::info,
                            (java.util.function.Consumer<String>) plugin.logger()::warning);
            if (result instanceof Runnable cleanup) {
                unregisterNightCoreBridge = cleanup;
            }
        } catch (ClassNotFoundException | NoClassDefFoundError absent) {
            // NightCore is not installed.
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            plugin.logger().warning("Could not register NightCore ItemBridge provider: " + failure.getMessage());
        }
    }

    public ItemSpecParser parser() {
        return parser;
    }

    public ItemLibrary library() {
        return library;
    }

    /**
     * The item an item name ({@code diamond_pickaxe}, {@code minecraft:diamond_pickaxe}) or an Allium item
     * alias ({@code dpick}) names, or null. A potion or spawner alias names its material.
     */
    @org.jetbrains.annotations.Nullable
    public Material material(String name) {
        Material material = Material.matchMaterial(name);
        if (material == null && database != null) {
            String alias = database.lookup(name);
            if (alias != null && !alias.contains(",")) material = Material.matchMaterial(alias.split("[; ]", 2)[0]);
        }
        return material != null && material.isItem() && !material.isAir() ? material : null;
    }

    public ItemDeliveryService delivery() {
        return delivery;
    }

    public SkullProfiles skulls() {
        return skulls;
    }

    private static final String PAPER_GIVE = "codes.castled.allium.command.paper.PaperBrigadierGive";
    private boolean paperGive;

    /**
     * On Paper 1.20.6+ {@code /give} is registered through Paper's Brigadier API, because Paper runs
     * legacy Bukkit commands under {@code /execute} with the initiating sender and no as/at
     * context. Allium's legacy labels are yielded first so only one {@code give} handles a call.
     * Elsewhere (Spigot, older Paper) the Bukkit command is used; there, {@code /execute ... run
     * give} resolves to vanilla's give with the right context.
     */
    private String registerGive(GiveCommand give) {
        if (plugin.getCommandManager().getFamilyPolicy().isDisabled("give")) {
            plugin.getCommandManager().register(give);
            return "disabled";
        }
        if (paperBrigadierAvailable() && plugin.javaPlugin() != null) {
            try {
                codes.castled.allium.command.CommandMapBridge.yieldCommandFamily(plugin.getServer(), PluginStart.bukkitPlugin(plugin), give.spec());
                Class.forName(PAPER_GIVE).getMethod("register", org.bukkit.plugin.java.JavaPlugin.class, GiveCommand.class,
                                String.class, java.util.function.Consumer.class)
                        .invoke(null, plugin.javaPlugin(), give, give.spec().description(),
                                (java.util.function.Consumer<java.util.Set<String>>) labels ->
                                        plugin.logger().info("/give registered through Paper's command API as " + labels + "."));
                paperGive = true;
                return "Paper command API";
            } catch (ReflectiveOperationException | LinkageError e) {
                plugin.logger().warning("Paper's command API is present but /give could not use it (" + e
                        + "); falling back to the Bukkit command, where /execute ... run give loses its context on Paper.");
            }
        }
        plugin.getCommandManager().register(give);
        return "Bukkit command";
    }

    private static boolean paperBrigadierAvailable() {
        try {
            Class.forName("io.papermc.paper.command.brigadier.Commands");
            Class.forName("io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents");
            org.bukkit.plugin.Plugin.class.getMethod("getLifecycleManager");
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /** Skull profile cache counters, or {@code null} while the module is disabled. */
    public SkullProfiles.Stats skullStats() {
        SkullProfiles current = skulls;
        return current == null ? null : current.stats();
    }

    @Override
    public void onDisable() {
        if (anvilColors != null) org.bukkit.event.HandlerList.unregisterAll(anvilColors);
        if (unregisterNightCoreBridge != null) {
            unregisterNightCoreBridge.run();
            unregisterNightCoreBridge = null;
        }
        if (paperGive) {
            try {
                Class.forName(PAPER_GIVE).getMethod("unbind").invoke(null);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // nothing was registered
            }
            paperGive = false;
        }
        if (skulls != null) {
            skulls.close();
            skulls = null;
        }
        library = null;
        delivery = null;
    }

    public GiveItemPolicy itemPolicy() {
        return itemPolicy;
    }

    public static GiveItemPolicy readItemPolicy(ConfigurationSection root) {
        if (root == null) return GiveItemPolicy.allowAll();
        Object rawPolicy = root.get("items.give.policy");
        if (rawPolicy == null) return GiveItemPolicy.allowAll();
        if (!(rawPolicy instanceof ConfigurationSection section)) {
            throw new IllegalArgumentException("items.give.policy must be a configuration section");
        }
        GiveItemPolicy.Mode mode = GiveItemPolicy.Mode.parse(section.getString("mode", "denylist"));
        List<String> deny = section.getStringList("deny");
        List<String> allow = section.getStringList("allow");
        boolean permBased = section.getBoolean("permission-based-spawn", false);
        return new GiveItemPolicy(mode, deny, allow, permBased);
    }

    @Override
    public int reloadOrder() {
        return 30;
    }

    @Override
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(org.bukkit.configuration.file.FileConfiguration candidateRoot) {
        GiveItemPolicy nextPolicy = readItemPolicy(candidateRoot);
        return codes.castled.allium.config.ReloadCoordinator.Prepared.of(() -> {
            itemPolicy = nextPolicy;
            reloadDatabase();
        });
    }
}
