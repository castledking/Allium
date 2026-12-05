package codes.castled.allium.module;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.AbstractModule;
import codes.castled.allium.item.AlliumItemDefinition;
import codes.castled.allium.item.ItemService;
import codes.castled.allium.item.ProviderKey;
import codes.castled.allium.pack.AssetManifest;
import codes.castled.allium.pack.CoreItems;
import codes.castled.allium.tool.BukkitToolEnvironment;
import codes.castled.allium.tool.ToolDefinitionLoader;
import codes.castled.allium.tool.definition.BuiltInItemSpec;
import codes.castled.allium.tool.definition.PermissionDefault;
import codes.castled.allium.tool.definition.ToolBehaviorType;
import codes.castled.allium.tool.definition.ToolDefinition;
import codes.castled.allium.tool.definition.ToolDefinitionParser;
import codes.castled.allium.tool.disarmer.DisarmBehavior;
import codes.castled.allium.tool.disarmer.DisarmBehaviorType;
import codes.castled.allium.tool.disarmer.DisarmListener;
import codes.castled.allium.tool.disarmer.DisarmParameters;
import codes.castled.allium.tool.disarmer.DisarmTool;
import codes.castled.allium.tool.disarmer.DisarmerCharges;
import codes.castled.allium.tool.disarmer.DisarmerVisualState;
import codes.castled.allium.tool.obliterator.ObliterateBehavior;
import codes.castled.allium.tool.obliterator.ObliterateBehaviorType;
import codes.castled.allium.tool.obliterator.ObliterateListener;
import codes.castled.allium.tool.obliterator.ObliterateParameters;
import codes.castled.allium.tool.obliterator.ObliterateTool;
import codes.castled.allium.tool.ToolCarrierSuppressionListener;
import codes.castled.allium.tool.felltree.FellTreeBehavior;
import codes.castled.allium.tool.felltree.FellTreeBehaviorType;
import codes.castled.allium.tool.felltree.FellTreeListener;
import codes.castled.allium.tool.felltree.FellTreeParameters;
import codes.castled.allium.tool.felltree.FellTreeTool;
import codes.castled.allium.tool.powertool.PowerToolBehavior;
import codes.castled.allium.tool.powertool.PowerToolBehaviorType;
import codes.castled.allium.tool.powertool.PowerToolListener;
import codes.castled.allium.tool.powertool.PowerToolSettings;
import codes.castled.allium.command.tools.PowerToolCommand;
import org.bukkit.Material;
import org.bukkit.event.HandlerList;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Staple tools, defined by {@code plugins/Allium/tools/*.yml}. Each enabled definition gets its
 * identity's bindings, its built-in item if it declares one, its permission nodes and, for core
 * pack items, its charge-state models; then one listener per behavior serves every definition
 * bound to it. Definitions load at enable only, so changes need a restart.
 */
public final class ToolsModule extends AbstractModule {

    private static final Map<String, ToolBehaviorType<?>> BEHAVIORS = Map.of(
            DisarmBehaviorType.ID, new DisarmBehaviorType(),
            ObliterateBehaviorType.ID, new ObliterateBehaviorType(),
            FellTreeBehaviorType.ID, new FellTreeBehaviorType(),
            PowerToolBehaviorType.ID, new PowerToolBehaviorType());

    /** The default definitions the jar ships, each installed once (tools/.defaults). */
    static final List<String> BUNDLED_DEFAULTS = List.of("mob_disarmer.yml", "phantom_obliterator.yml", "lazy_axe.yml", "handcuffs.yml",
            "claim_handcuffs.yml");
    /** The state key a restraining tool carries while its holder restrains someone with it. */
    static final String STATE_RESTRAINING = "restraining";

    private final List<String> registeredItems = new ArrayList<>();
    private final List<String> registeredPermissions = new ArrayList<>();
    private final List<String> modelSelectors = new ArrayList<>();
    /** Powertools whose items show a restraining state (the handcuffs). */
    private final java.util.Set<String> restrainingTools = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private DisarmListener disarmListener;
    private DisarmBehavior disarm;
    private ObliterateListener obliterateListener;
    private ObliterateBehavior obliterate;
    private FellTreeListener fellTreeListener;
    private FellTreeBehavior fellTree;
    private PowerToolBehavior powerTools;
    private PowerToolListener powerToolListener;
    private codes.castled.allium.tool.powertool.LegacyVoucherListener legacyVouchers;
    private ToolCarrierSuppressionListener carrierSuppression;
    private codes.castled.allium.ride.Rides rides;
    private codes.castled.allium.ride.ClaimBans claimBans;
    private ToolDefinitionLoader.Loaded loaded;
    private Set<String> cachedCoreItems = Set.of();

    public ToolsModule(PluginStart plugin) {
        super(plugin);
    }

    @Override
    public String getName() {
        return "tools";
    }

    @Override
    public void onEnable() {
        ToolDefinitionLoader loader = new ToolDefinitionLoader(plugin.getDataFolder(), plugin::getResource,
                BUNDLED_DEFAULTS, plugin.logger()::info, plugin.logger()::warning);
        try {
            loader.install(plugin.getConfig().getConfigurationSection("tools.mob-disarmer"));
        } catch (IOException e) {
            plugin.logger().warning("Could not create " + ToolDefinitionLoader.DIRECTORY + "/: " + e.getMessage());
        }
        ItemService items = plugin.getItemService();
        carrierSuppression = new ToolCarrierSuppressionListener(plugin, items);
        carrierSuppression.enable();
        cachedCoreItems = CoreItems.definitions(plugin.getPackManifest()).stream()
                .map(AlliumItemDefinition::id).collect(Collectors.toSet());
        initPowerToolsRuntime(items, loader.directory(), cachedCoreItems);
        loadAndActivateTools(loader, items, cachedCoreItems);
    }

    private void initPowerToolsRuntime(ItemService items, java.io.File toolsDir, Set<String> coreItems) {
        PowerToolSettings ptSettings = PowerToolSettings.fromConfig(plugin.getConfig().getConfigurationSection("powertools"));
        powerTools = new PowerToolBehavior(
                plugin,
                items,
                plugin.getProtectionService(),
                plugin.getScheduler(),
                plugin.getMessageManager()::send,
                plugin.logger()::warning,
                System::currentTimeMillis,
                new Random(),
                toolsDir,
                () -> new BukkitToolEnvironment(coreItems, plugin.getLanguageManager()::hasKey),
                ptSettings
        );
        powerTools.actions().register(codes.castled.allium.tool.powertool.PowerToolAction.TYPE_GRANT,
                new codes.castled.allium.tool.powertool.PermissionGrantAction(
                        plugin,
                        () -> codes.castled.allium.creative.manage.CreativeAccess.current(plugin.getServer()),
                        plugin.getScheduler(), plugin.getMessageManager()::send, plugin.logger()::info, plugin.logger()::warning,
                        new Random(), this::singleUseCopy));
        rides = new codes.castled.allium.ride.Rides(plugin);
        rides.enable();
        codes.castled.allium.ride.Rides activeRides = rides;
        powerTools.setActivationGuard(activeRides::isRestrained);
        var claims = new codes.castled.allium.ride.GpExpansionClaims(() -> plugin.getServer().getPluginManager());
        var rideActions = new codes.castled.allium.ride.RideActions(rides, plugin.getProtectionService(),
                plugin.getMessageManager()::send, this::title, org.bukkit.entity.Entity::getName, claims);
        claimBans = new codes.castled.allium.ride.ClaimBans(plugin, rides, claims, plugin.getScheduler(), plugin.getServer()::getPlayer,
                plugin.getMessageManager()::send, this::title, plugin.logger()::info);
        powerTools.actions().register(codes.castled.allium.tool.powertool.PowerToolAction.TYPE_CLAIM_BAN, claimBans.action());
        rides.addListener(new codes.castled.allium.ride.Rides.RideListener() {
            @Override
            public void restraintsChanged(java.util.UUID carrier) {
                org.bukkit.entity.Player player = plugin.getServer().getPlayer(carrier);
                if (player == null) return;
                codes.castled.allium.scheduler.BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player,
                        () -> showRestraining(carrier));
                // Q lets go while the handcuffs are out of the inventory; they come back when the
                // drop is cancelled, so look again once the event is over.
                codes.castled.allium.scheduler.BukkitServerThread.runFor(plugin, plugin.getScheduler(), player,
                        () -> showRestraining(carrier), () -> {}, 0L);
            }
        });
        powerTools.actions().register(codes.castled.allium.tool.powertool.PowerToolAction.TYPE_RIDE, rideActions.ride());
        powerTools.actions().register(codes.castled.allium.tool.powertool.PowerToolAction.TYPE_MOUNT, rideActions.mount());
        powerTools.actions().register(codes.castled.allium.tool.powertool.PowerToolAction.TYPE_RELEASE, rideActions.release());
        powerToolListener = new PowerToolListener(powerTools);
        plugin.getServer().getPluginManager().registerEvents(powerToolListener, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        legacyVouchers = new codes.castled.allium.tool.powertool.LegacyVoucherListener(plugin, powerTools, items,
                plugin.getMessageManager()::send, plugin.logger()::info, plugin.logger()::warning);
        plugin.getServer().getPluginManager().registerEvents(legacyVouchers, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        plugin.getCommandManager().register(new PowerToolCommand(plugin, () -> powerTools, () -> this));
        plugin.getCommandManager().register(new codes.castled.allium.command.tools.VoucherCommand(plugin, () -> powerTools, () -> this));
        plugin.getCommandManager().register(new codes.castled.allium.command.tools.UnrestrainCommand(plugin));
    }

    private void loadAndActivateTools(ToolDefinitionLoader loader, ItemService items, Set<String> coreItems) {
        BukkitToolEnvironment environment = new BukkitToolEnvironment(coreItems, plugin.getLanguageManager()::hasKey);
        loaded = loader.load(BEHAVIORS, environment, items::resolveBoundBehaviorId);

        for (ToolDefinitionParser.Result rejected : loaded.rejected()) {
            plugin.logger().warning("Tool definition " + rejected.file() + " is invalid and was not loaded:");
            rejected.diagnostics().forEach(line -> plugin.logger().warning("  " + line));
        }
        for (ToolDefinition definition : loaded.definitions()) {
            if (!definition.enabled()) {
                plugin.logger().info(definition.name() + " is disabled (" + definition.file() + ": enabled: false).");
            }
        }

        List<DisarmTool> disarmTools = new ArrayList<>();
        List<ObliterateTool> obliterateTools = new ArrayList<>();
        List<FellTreeTool> fellTreeTools = new ArrayList<>();
        List<ToolDefinition> powerToolDefs = new ArrayList<>();
        for (ToolDefinition definition : loaded.enabled()) {
            if (powerTools != null && powerTools.isAddonTool(definition.id())) {
                plugin.logger().warning("Ignoring " + definition.file() + ": " + definition.id() + " belongs to an addon.");
                continue;
            }
            if (PowerToolBehaviorType.ID.equals(definition.behavior())) {
                registerPermissions(definition);
                powerToolDefs.add(definition);
                continue;
            }
            register(items, definition);
            if (DisarmBehaviorType.ID.equals(definition.behavior())) {
                disarmTools.add(new DisarmTool(definition, System::nanoTime));
            } else if (ObliterateBehaviorType.ID.equals(definition.behavior())) {
                obliterateTools.add(new ObliterateTool(definition, System::nanoTime));
            } else if (FellTreeBehaviorType.ID.equals(definition.behavior())) {
                fellTreeTools.add(new FellTreeTool(definition));
            }
        }
        if (powerTools != null) {
            for (ToolDefinition def : powerToolDefs) {
                installRestrainingSelector(items, def);
                powerTools.registerDefinition(def);
            }
            if (!powerToolDefs.isEmpty()) {
                plugin.logger().info("Loaded " + powerToolDefs.size() + " powertool definition(s): "
                        + powerToolDefs.stream().map(ToolDefinition::localId).collect(Collectors.joining(", ")) + ".");
            }
        }
        enableObliterate(items, obliterateTools);
        enableFellTree(items, fellTreeTools);
        if (disarmTools.isEmpty()) {
            plugin.logger().info("No " + DisarmBehaviorType.ID + " tool is enabled.");
            return;
        }
        disarm = new DisarmBehavior(items, plugin.getProtectionService(), plugin.getMessageManager()::send,
                plugin.logger()::warning, System::currentTimeMillis, new Random(), disarmTools);
        disarmListener = new DisarmListener(disarm);
        plugin.getServer().getPluginManager().registerEvents(disarmListener, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        for (DisarmTool tool : disarmTools) {
            DisarmParameters parameters = tool.parameters();
            plugin.logger().info(tool.name() + " enabled (" + tool.definition().file() + ", " + tool.id() + " -> "
                    + DisarmBehaviorType.ID + "): appearance " + tool.definition().appearance() + ", "
                    + parameters.rules().maxCharges() + " charges, recharge " + parameters.rules().rechargeMillis() / 1000L
                    + "s, radius " + parameters.radius() + ", protection hooks " + plugin.getProtectionService().hookNames()
                    + " + check event.");
        }
    }

    /** Hot-reloads all tool definitions (both staple tools and powertools) on the fly. */
    public void reloadAllTools() {
        unloadStapleTools();
        if (powerTools != null) {
            powerTools.updateSettings(PowerToolSettings.fromConfig(plugin.getConfig().getConfigurationSection("powertools")));
            powerTools.clearRegistry();
        }
        ToolDefinitionLoader loader = new ToolDefinitionLoader(plugin.getDataFolder(), plugin::getResource,
                BUNDLED_DEFAULTS, plugin.logger()::info, plugin.logger()::warning);
        loadAndActivateTools(loader, plugin.getItemService(), cachedCoreItems);
    }

    public void reloadPowerTools() {
        reloadAllTools();
    }

    public PowerToolBehavior powerTools() {
        return powerTools;
    }

    /** A fresh copy of a single-use consumable powertool (a voucher), to give back; null for any other tool. */
    @org.jetbrains.annotations.Nullable
    private org.bukkit.inventory.ItemStack singleUseCopy(String toolId) {
        PowerToolBehavior tools = powerTools;
        if (tools == null) return null;
        return tools.registryTool(toolId)
                .filter(definition -> {
                    var uses = definition.parameters(codes.castled.allium.tool.powertool.PowerToolParameters.class).uses();
                    return uses.max() == 1 && uses.consumeOnEmpty();
                })
                .flatMap(definition -> tools.createToolItem(definition.localId(), 1).itemStack())
                .orElse(null);
    }

    /** Errors the tool parser finds in a powertool document named {@code name}; empty when it would load. */
    public List<String> validatePowerTool(String name, Map<String, Object> document) {
        ToolDefinitionParser.Result result = ToolDefinitionParser.parse(ToolDefinitionLoader.DIRECTORY + "/" + name + ".yml", document,
                Map.of(PowerToolBehaviorType.ID, new PowerToolBehaviorType()),
                new BukkitToolEnvironment(cachedCoreItems, plugin.getLanguageManager()::hasKey));
        return result.valid() ? List.of() : result.errors();
    }

    public List<String> enabledToolLocalIds() {
        List<String> out = new ArrayList<>();
        if (loaded != null) {
            loaded.enabled().forEach(d -> out.add(d.localId()));
        }
        if (powerTools != null) {
            for (String id : powerTools.registryLocalIds()) {
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    private void enableObliterate(ItemService items, List<ObliterateTool> tools) {
        if (tools.isEmpty()) {
            return;
        }
        obliterate = new ObliterateBehavior(items, plugin.getProtectionService(), plugin.getMessageManager()::send,
                plugin.logger()::warning, System::currentTimeMillis, new Random(), tools);
        obliterateListener = new ObliterateListener(obliterate);
        plugin.getServer().getPluginManager().registerEvents(obliterateListener, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        for (ObliterateTool tool : tools) {
            ObliterateParameters parameters = tool.parameters();
            plugin.logger().info(tool.name() + " enabled (" + tool.definition().file() + ", " + tool.id() + " -> "
                    + ObliterateBehaviorType.ID + "): appearance " + tool.definition().appearance() + ", "
                    + parameters.rules().maxCharges() + " charges, recharge " + parameters.rules().rechargeMillis() / 1000L
                    + "s, radius " + parameters.radius() + ", targets " + parameters.entityTypes()
                    + (parameters.attributedKill() ? ", kills as the player" : ", silent kills") + ".");
        }
    }

    private void enableFellTree(ItemService items, List<FellTreeTool> tools) {
        if (tools.isEmpty()) {
            return;
        }
        fellTree = new FellTreeBehavior(plugin, items, plugin.getProtectionService(), plugin.getScheduler(),
                plugin.getMessageManager()::send, plugin.logger()::warning, System::currentTimeMillis,
                new Random(), tools);
        fellTreeListener = new FellTreeListener(fellTree);
        plugin.getServer().getPluginManager().registerEvents(fellTreeListener, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
        for (FellTreeTool tool : tools) {
            FellTreeParameters parameters = tool.parameters();
            plugin.logger().info(tool.name() + " enabled (" + tool.definition().file() + ", " + tool.id() + " -> "
                    + FellTreeBehaviorType.ID + "): appearance " + tool.definition().appearance() + ", "
                    + "max blocks " + parameters.maxBlocks() + ", speed " + parameters.blocksPerTick() + " b/t, mode "
                    + (parameters.breakAsPlayer() ? "break-as-player" : "direct") + ".");
        }
    }

    private void register(ItemService items, ToolDefinition definition) {
        BuiltInItemSpec item = definition.item();
        if (item != null) {
            Material material = Material.matchMaterial(item.material());
            items.registerAlliumItem(new AlliumItemDefinition(definition.localId(), material, definition.id(), false,
                    item.customModelData(), item.name(), Map.of(), true,
                    item.lore(), item.enchantments(), item.unbreakable(), item.hideFlags()));
            registeredItems.add(definition.localId());
        }
        items.registerSignedBehavior(definition.id());
        items.setPreferredAppearanceForBehavior(definition.id(), definition.appearance());
        for (ProviderKey key : definition.boundAppearances()) {
            items.bindAppearanceToBehavior(key, definition.id());
        }
        registerPermissions(definition);
        if (DisarmBehaviorType.ID.equals(definition.behavior())) {
            installChargeVisuals(items, definition, definition.parameters(DisarmParameters.class).rules().maxCharges());
        } else if (ObliterateBehaviorType.ID.equals(definition.behavior())) {
            installChargeVisuals(items, definition, definition.parameters(ObliterateParameters.class).rules().maxCharges());
        }
    }

    /** Declares the definition's nodes that no plugin.yml declares, with the slot's default holders. */
    private void registerPermissions(ToolDefinition definition) {
        PluginManager manager = plugin.getServer().getPluginManager();
        ToolBehaviorType<?> type = BEHAVIORS.get(definition.behavior());
        for (Map.Entry<String, PermissionDefault> slot : type.permissionSlots().entrySet()) {
            String node = definition.permission(slot.getKey());
            if (manager.getPermission(node) != null) {
                continue;
            }
            manager.addPermission(new Permission(node, definition.name() + " (" + slot.getKey() + ")",
                    slot.getValue() == PermissionDefault.EVERYONE
                            ? org.bukkit.permissions.PermissionDefault.TRUE
                            : org.bukkit.permissions.PermissionDefault.OP));
            registeredPermissions.add(node);
        }
    }

    /**
     * A core pack tool with charges (the built-in Mob Disarmer and Phantom Obliterator) shows its
     * charge state by model selection from the pack manifest, scaled to its own definition's charges.
     */
    private void installChargeVisuals(ItemService items, ToolDefinition definition, int max) {
        if (definition.item() != null) {
            return;
        }
        Optional<AssetManifest.Tool> tool = plugin.getPackManifest().tool(definition.localId());
        if (tool.isEmpty()) {
            return; // not a core pack tool: a provider-only definition has no built-in item to restyle
        }
        if (tool.get().states().isEmpty()) {
            plugin.logger().warning("The core pack manifest has no " + definition.localId() + " visuals; built-in "
                    + definition.name() + "s keep one model.");
            return;
        }
        Map<String, Integer> byState = new HashMap<>();
        tool.get().states().forEach(state -> byState.put(state.key(), state.customModelData()));
        items.setModelSelector(definition.localId(), state -> {
            DisarmerVisualState visual = DisarmerVisualState.of(DisarmerCharges.fromState(state, max), max);
            return byState.get((visual == DisarmerVisualState.BROKEN ? DisarmerVisualState.EMPTY : visual).key());
        });
        modelSelectors.add(definition.localId());
    }

    private void unloadStapleTools() {
        ItemService items = plugin.getItemService();
        modelSelectors.forEach(id -> items.setModelSelector(id, null));
        modelSelectors.clear();
        restrainingTools.clear();
        registeredItems.forEach(items::unregisterAlliumItem);
        registeredItems.clear();
        PluginManager manager = plugin.getServer().getPluginManager();
        registeredPermissions.forEach(manager::removePermission);
        registeredPermissions.clear();
        if (disarmListener != null) {
            HandlerList.unregisterAll(disarmListener);
            disarmListener = null;
        }
        if (obliterateListener != null) {
            HandlerList.unregisterAll(obliterateListener);
            obliterateListener = null;
        }
        if (fellTree != null) {
            fellTree.disable();
            fellTree = null;
        }
        if (fellTreeListener != null) {
            HandlerList.unregisterAll(fellTreeListener);
            fellTreeListener = null;
        }
        disarm = null;
        obliterate = null;
        fellTree = null;
        loaded = null;
    }

    @Override
    public void onDisable() {
        unloadStapleTools();
        if (carrierSuppression != null) {
            carrierSuppression.disable();
            carrierSuppression = null;
        }
        if (powerToolListener != null) {
            HandlerList.unregisterAll(powerToolListener);
            powerToolListener = null;
        }
        if (legacyVouchers != null) {
            HandlerList.unregisterAll(legacyVouchers);
            legacyVouchers = null;
        }
        if (powerTools != null) {
            powerTools.disable();
            powerTools = null;
        }
        if (claimBans != null) {
            claimBans.disable();
            claimBans = null;
        }
        if (rides != null) {
            rides.disable();
            rides = null;
        }
    }

    private void title(org.bukkit.entity.Player player, codes.castled.allium.message.Messages title,
                       codes.castled.allium.message.Messages subtitle, int fadeIn, int stay, int fadeOut, String... replacements) {
        var messages = plugin.getMessageManager();
        String top = messages.resolve(title, replacements);
        String bottom = messages.resolve(subtitle, replacements);
        player.sendTitle(top == null ? "" : codes.castled.allium.text.TextFormatter.toLegacy(top),
                bottom == null ? "" : codes.castled.allium.text.TextFormatter.toLegacy(bottom), fadeIn, stay, fadeOut);
    }

    /**
     * A powertool on a core pack item with {@code default} and {@code restrained} states (the
     * handcuffs) shows the restrained model while its holder restrains someone with it.
     */
    private void installRestrainingSelector(ItemService items, ToolDefinition definition) {
        ProviderKey appearance = definition.appearance();
        if (!ProviderKey.ALLIUM.equals(appearance.provider())) {
            return;
        }
        var tool = plugin.getPackManifest().tool(appearance.id());
        if (tool.isEmpty()) {
            return;
        }
        Map<String, Integer> byState = new HashMap<>();
        tool.get().states().forEach(state -> byState.put(state.key(), state.customModelData()));
        Integer idle = byState.get("default");
        Integer restrained = byState.get("restrained");
        if (idle == null || restrained == null) {
            return;
        }
        items.setModelSelector(appearance.id(), state -> "true".equals(state.get(STATE_RESTRAINING)) ? restrained : idle);
        modelSelectors.add(appearance.id());
        restrainingTools.add(definition.id());
    }

    /**
     * Sets the restraining state on {@code carrier}'s restraining tools: on for each tool they
     * restrain someone with, off for the rest, as pre-recode Allium switched every pair of handcuffs
     * in the inventory.
     */
    private void showRestraining(java.util.UUID carrierId) {
        org.bukkit.entity.Player carrier = plugin.getServer().getPlayer(carrierId);
        codes.castled.allium.ride.Rides active = rides;
        if (carrier == null || active == null || restrainingTools.isEmpty()) {
            return;
        }
        ItemService items = plugin.getItemService();
        var inventory = carrier.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            org.bukkit.inventory.ItemStack stack = inventory.getItem(slot);
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            var ref = items.identify(stack).orElse(null);
            String tool = ref == null ? null : ref.behaviorId().orElse(null);
            if (tool == null || !restrainingTools.contains(tool)) {
                continue;
            }
            boolean restraining = active.restrains(carrierId, tool);
            if (restraining == "true".equals(ref.stateData().get(STATE_RESTRAINING))) {
                continue;
            }
            if (items.updateState(stack, Map.of(STATE_RESTRAINING, Boolean.toString(restraining)))) {
                inventory.setItem(slot, stack);
            }
        }
    }

    /** The obliterate behavior, or {@code null} when no Phantom Obliterator is enabled. */
    public ObliterateBehavior obliterate() {
        return obliterate;
    }

    /** The fell tree behavior, or {@code null} when no Lazy Axe is enabled. */
    /**
     * The disabled definition (enabled: false) that owns {@code appearance}, if any: its item still
     * exists, but it has no behavior until the definition is enabled and the server restarts.
     */
    public java.util.Optional<ToolDefinition> disabledDefinitionFor(codes.castled.allium.item.ProviderKey appearance) {
        if (loaded == null) {
            return java.util.Optional.empty();
        }
        return loaded.definitions().stream()
                .filter(d -> !d.enabled() && d.boundAppearances().contains(appearance))
                .findFirst();
    }

    public FellTreeBehavior fellTree() {
        return fellTree;
    }

    /** The disarm behavior, or {@code null} when no disarm tool is enabled. */
    public DisarmBehavior disarm() {
        return disarm;
    }

    /** What the last enable loaded, for diagnostics. */
    public Map<String, List<String>> loadReport() {
        Map<String, List<String>> report = new LinkedHashMap<>();
        if (loaded != null) {
            loaded.definitions().forEach(d -> report.put(d.file(), List.of(d.enabled() ? "enabled " + d.id() : "disabled " + d.id())));
            loaded.rejected().forEach(r -> report.put(r.file(), r.diagnostics()));
        }
        return report;
    }

    @Override
    public int reloadOrder() {
        return 105;
    }

    @Override
    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(org.bukkit.configuration.file.FileConfiguration candidateRoot) {
        return codes.castled.allium.config.ReloadCoordinator.Prepared.of(this::reloadPowerTools);
    }
}
