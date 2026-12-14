package codes.castled.allium.item;

import codes.castled.allium.core.FaultInjection;
import codes.castled.allium.pack.AssetManifest;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Central S04/S05 item contract service for parsing, creating, signing, identifying,
 * matching, cloning, refreshing, and serializing vanilla, Allium, and external-provider items.
 */
@SuppressWarnings("deprecation")
public final class ItemService {

    public static final String NAMESPACE = "allium";
    public static final String LEGACY_CARDS_NAMESPACE = "alliumcards";

    public static final NamespacedKey KEY_SCHEMA_VERSION = new NamespacedKey(NAMESPACE, "schema_version");
    public static final NamespacedKey KEY_PROVIDER = new NamespacedKey(NAMESPACE, "provider");
    public static final NamespacedKey KEY_ITEM_ID = new NamespacedKey(NAMESPACE, "item_id");
    public static final NamespacedKey KEY_BEHAVIOR_ID = new NamespacedKey(NAMESPACE, "behavior_id");
    public static final NamespacedKey KEY_INSTANCE_UUID = new NamespacedKey(NAMESPACE, "instance_uuid");
    public static final NamespacedKey KEY_SIGNATURE = new NamespacedKey(NAMESPACE, "signature");
    public static final NamespacedKey KEY_LEGACY_CUSTOM_ITEM_ID = new NamespacedKey(NAMESPACE, "custom_item_id");
    public static final NamespacedKey KEY_LEGACY_NEXO_ID = new NamespacedKey(ProviderKey.NEXO, "id");
    public static final String STATE_KEY_PREFIX = "state_";

    private final Map<String, ItemProviderAdapter> providers = new ConcurrentHashMap<>();
    private record ItemVariants(Set<String> names, BiConsumer<ItemStack, String> initialize) {}
    private record AddonReferences(ProviderKey preferred, Set<String> aliases) {}
    private static final Set<String> RESERVED_NAMESPACES = Set.of("minecraft", "allium", "nexo", "oraxen",
            "craftengine", "ce", "ci", "custom", "vanilla", LEGACY_CARDS_NAMESPACE);

    private final Map<String, ItemVariants> variantsByItem = new ConcurrentHashMap<>();
    private final Map<String, AddonReferences> addonReferences = new ConcurrentHashMap<>();
    private final Map<String, String> addonAliasIds = new ConcurrentHashMap<>();
    private final Map<NamespacedKey, Recipe> addonRecipes = new ConcurrentHashMap<>();
    private final Map<NamespacedKey, Set<ItemRef>> addonRecipeAllowedIngredients = new ConcurrentHashMap<>();
    private final Map<String, Consumer<ItemStack>> decorations = new ConcurrentHashMap<>();
    private final Set<String> internalItems = ConcurrentHashMap.newKeySet();
    private final Map<String, AlliumItemDefinition> alliumDefinitions = new ConcurrentHashMap<>();
    private final Map<ProviderKey, String> appearanceToBehavior = new ConcurrentHashMap<>();
    private final Set<String> stackableSignedBehaviors = ConcurrentHashMap.newKeySet();
    private final Map<String, ProviderKey> behaviorPreferredAppearance = new ConcurrentHashMap<>();
    private final Set<String> privilegedBehaviors = ConcurrentHashMap.newKeySet();
    private final Set<String> signedBehaviors = ConcurrentHashMap.newKeySet();
    private final Map<String, ModelSelector> modelSelectors = new ConcurrentHashMap<>();
    private volatile Map<String, AssetManifest.Tool> coreToolModels = Map.of();
    private final Set<String> warnedDiagnostics = ConcurrentHashMap.newKeySet();
    private volatile long privilegedAdoptionWindowUntilEpochMillis = 0L;

    private final Function<Material, ItemStack> itemStackFactory;
    private final ItemHmacSigner hmacSigner;
    private final Consumer<String> diagnosticLogger;

    public ItemService() {
        this(ItemStack::new, ItemHmacSigner.randomEphemeral(), msg -> {});
    }

    public ItemService(ItemHmacSigner hmacSigner, Consumer<String> diagnosticLogger) {
        this(ItemStack::new, hmacSigner, diagnosticLogger);
    }

    public ItemService(Function<Material, ItemStack> itemStackFactory) {
        this(itemStackFactory, ItemHmacSigner.randomEphemeral(), msg -> {});
    }

    public ItemService(
            Function<Material, ItemStack> itemStackFactory,
            ItemHmacSigner hmacSigner,
            Consumer<String> diagnosticLogger
    ) {
        this.itemStackFactory = Objects.requireNonNull(itemStackFactory, "itemStackFactory");
        this.hmacSigner = Objects.requireNonNull(hmacSigner, "hmacSigner");
        this.diagnosticLogger = Objects.requireNonNull(diagnosticLogger, "diagnosticLogger");
        registerProvider(new VanillaItemProviderAdapter());
        registerProvider(new BuiltInAlliumProviderAdapter());
    }

    public ItemHmacSigner getHmacSigner() {
        return hmacSigner;
    }

    public void resetDiagnosticsOnReload() {
        warnedDiagnostics.clear();
        ProviderKey.resetDeprecationWarnings();
    }

    public void registerProvider(ItemProviderAdapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        providers.put(adapter.providerName().trim().toLowerCase(Locale.ROOT), adapter);
    }

    public Optional<ItemProviderAdapter> getProvider(String providerName) {
        if (providerName == null) return Optional.empty();
        return Optional.ofNullable(providers.get(providerName.trim().toLowerCase(Locale.ROOT)));
    }

    public void registerAlliumItem(AlliumItemDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        alliumDefinitions.put(definition.id(), definition);
        if (definition.behaviorId() != null) {
            appearanceToBehavior.put(definition.providerKey(), definition.behaviorId());
            behaviorPreferredAppearance.putIfAbsent(definition.behaviorId(), definition.providerKey());
            if (definition.privileged()) {
                privilegedBehaviors.add(definition.behaviorId());
            }
            if (definition.signed()) {
                signedBehaviors.add(definition.behaviorId());
            }
        }
    }

    public void registerStackableSignedItem(AlliumItemDefinition definition) {
        if (!definition.privileged()) {
            throw new IllegalArgumentException("Stackable signed definitions must require signatures");
        }
        registerAlliumItem(definition);
        stackableSignedBehaviors.add(definition.behaviorId());
    }

    /**
     * Removes an Allium item definition (an addon's, when the addon disables). Existing stacks keep
     * their stamps; they identify again once the definition is registered again.
     */
    public synchronized void unregisterAlliumItem(String id) {
        AlliumItemDefinition definition = alliumDefinitions.remove(id.trim().toLowerCase(Locale.ROOT));
        if (definition == null || definition.behaviorId() == null) {
            return;
        }
        internalItems.remove(definition.id());
        AddonReferences references = addonReferences.remove(definition.id());
        if (references != null) references.aliases().forEach(alias -> addonAliasIds.remove(alias, definition.id()));
        variantsByItem.remove(definition.id());
        decorations.remove(definition.id());
        appearanceToBehavior.remove(definition.providerKey(), definition.behaviorId());
        behaviorPreferredAppearance.remove(definition.behaviorId(), definition.providerKey());
        signedBehaviors.remove(definition.behaviorId());
        stackableSignedBehaviors.remove(definition.behaviorId());
        privilegedBehaviors.remove(definition.behaviorId());
    }

    public void registerRecipe(NamespacedKey key, Recipe recipe) {
        addonRecipes.put(key, recipe);
        addonRecipeAllowedIngredients.remove(key);
    }

    public void registerRecipe(NamespacedKey key, Recipe recipe, Collection<ItemRef> allowedIngredients) {
        addonRecipes.put(key, recipe);
        if (allowedIngredients == null || allowedIngredients.isEmpty()) {
            addonRecipeAllowedIngredients.remove(key);
        } else {
            addonRecipeAllowedIngredients.put(key, Set.copyOf(allowedIngredients));
        }
    }

    public void removeRecipe(NamespacedKey key) {
        addonRecipes.remove(key);
        addonRecipeAllowedIngredients.remove(key);
    }

    public boolean isAddonCraftIngredient(ItemStack stack, @Nullable Recipe actual) {
        if (!(actual instanceof org.bukkit.Keyed keyed)) return false;
        Recipe recipe = addonRecipes.get(keyed.getKey());
        if (recipe == null || identifyBehavior(stack).isEmpty()) return false;
        Set<ItemRef> allowed = addonRecipeAllowedIngredients.get(keyed.getKey());
        if (allowed != null && !allowed.isEmpty()) {
            return allowed.stream().anyMatch(ref -> matches(stack, ref));
        }
        Collection<RecipeChoice> choices;
        if (recipe instanceof ShapedRecipe shaped) choices = shaped.getChoiceMap().values();
        else if (recipe instanceof ShapelessRecipe shapeless) choices = shapeless.getChoiceList();
        else return false;
        return choices.stream().anyMatch(choice -> matchesRecipeChoice(stack, choice));
    }

    public boolean isAddonCookingIngredient(ItemStack stack, InventoryType type, @Nullable ItemStack result) {
        if (identifyBehavior(stack).isEmpty()) return false;
        for (Map.Entry<NamespacedKey, Recipe> entry : addonRecipes.entrySet()) {
            Recipe recipe = entry.getValue();
            if (!(recipe instanceof CookingRecipe<?> cooking)) continue;
            boolean station = switch (type) {
                case FURNACE -> recipe instanceof org.bukkit.inventory.FurnaceRecipe;
                case BLAST_FURNACE -> recipe instanceof org.bukkit.inventory.BlastingRecipe;
                case SMOKER -> recipe instanceof org.bukkit.inventory.SmokingRecipe;
                default -> false;
            };
            if (!station) continue;
            Set<ItemRef> allowed = addonRecipeAllowedIngredients.get(entry.getKey());
            boolean inputMatched = allowed != null && !allowed.isEmpty()
                    ? allowed.stream().anyMatch(ref -> matches(stack, ref))
                    : matchesRecipeChoice(stack, cooking.getInputChoice());
            if (!inputMatched) continue;
            if (result == null || matchesRecipeItem(result, recipe.getResult())) return true;
        }
        return false;
    }

    /**
     * Matches a candidate stack against a registered {@link RecipeChoice} using verified Allium
     * item identity when the template is a custom item, so rotated signing keys and valid cosmetic
     * variations still match while unsigned lookalikes and tampered items are rejected.
     */
    boolean matchesRecipeChoice(@Nullable ItemStack candidate, @Nullable RecipeChoice choice) {
        if (candidate == null || !(choice instanceof RecipeChoice.ExactChoice exact)) return false;
        java.util.List<ItemStack> templates = exact.getChoices();
        if (templates == null || templates.isEmpty()) {
            return exact.test(candidate);
        }
        for (ItemStack template : templates) {
            if (matchesRecipeItem(candidate, template)) {
                return true;
            }
        }
        return false;
    }

    boolean matchesRecipeItem(@Nullable ItemStack candidate, @Nullable ItemStack template) {
        if (candidate == null || template == null) return false;
        Optional<ItemRef> templateRef = identify(template);
        if (templateRef.isPresent()) {
            ItemRef expected = templateRef.get();
            if (expected.behaviorId().isPresent() || !expected.appearance().isVanilla()) {
                return matches(candidate, expected);
            }
        }
        if (identifyBehavior(candidate).isPresent() || hasAlliumClaimMetadata(candidate)) {
            return false;
        }
        return template.isSimilar(candidate);
    }

    private static boolean hasAlliumClaimMetadata(@Nullable ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return false;
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        return pdc != null && (pdc.has(KEY_BEHAVIOR_ID, PersistentDataType.STRING)
                || pdc.has(KEY_SIGNATURE, PersistentDataType.STRING));
    }

    public void decorate(String id, Consumer<ItemStack> decoration) {
        decorations.put(id, decoration);
    }

    public void registerVariants(String id, Collection<String> names,
                                 BiConsumer<ItemStack, String> initialize) {
        Set<String> accepted = Set.copyOf(names);
        if (accepted.stream().anyMatch(name -> !name.matches("[a-z0-9_]+"))) {
            throw new IllegalArgumentException("Invalid item variant name for " + id);
        }
        if (variantsByItem.putIfAbsent(id, new ItemVariants(accepted, Objects.requireNonNull(initialize))) != null) {
            throw new IllegalArgumentException("Variants already registered for " + id);
        }
    }

    public Set<String> variantNames(String reference) {
        try {
            ProviderKey key = canonicalItemKey(ProviderKey.parse(reference), !reference.contains(":"));
            ItemVariants variants = key.isAllium() ? variantsByItem.get(key.id()) : null;
            return variants == null ? Set.of() : variants.names();
        } catch (IllegalArgumentException invalid) {
            return Set.of();
        }
    }

    public boolean applyVariant(ItemStack stack, String name) {
        var identity = identify(stack).orElse(null);
        if (identity == null || !identity.appearance().isAllium()) return false;
        String id = identity.appearance().id();
        ItemVariants variants = variantsByItem.get(id);
        var definition = alliumDefinitions.get(id);
        if (variants == null || definition == null || !Optional.of(definition.behaviorId()).equals(identity.behaviorId())
                || !variants.names().contains(name)) return false;
        variants.initialize().accept(stack, name);
        return true;
    }

    /**
     * The definition whose behavior this is. Built-in behaviors are {@code allium:<id>}; an addon's
     * are {@code <addon>:<id>}, so the lookup goes by behavior, not by namespace.
     */
    @Nullable
    private AlliumItemDefinition definitionForBehavior(String behaviorId) {
        if (behaviorId.startsWith(ProviderKey.ALLIUM + ":")) {
            AlliumItemDefinition def = alliumDefinitions.get(behaviorId.substring((ProviderKey.ALLIUM + ":").length()));
            if (def != null && behaviorId.equals(def.behaviorId())) {
                return def;
            }
        }
        for (AlliumItemDefinition def : alliumDefinitions.values()) {
            if (behaviorId.equals(def.behaviorId())) {
                return def;
            }
        }
        return null;
    }

    public void registerPrivilegedBehavior(String behaviorId) {
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalized != null) {
            privilegedBehaviors.add(normalized);
        }
    }

    public boolean isPrivilegedBehavior(@Nullable String behaviorId) {
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        return normalized != null && privilegedBehaviors.contains(normalized);
    }

    /**
     * Marks a behavior whose new stacks carry an instance UUID and MAC without requiring one.
     */
    /**
     * Chooses a built-in item's {@code custom_model_data} from its state, so state visuals (for
     * example Mob Disarmer charges) are model selections on the same stack, never item swaps.
     */
    @FunctionalInterface
    public interface ModelSelector {
        /** @return the model data for this state, or {@code null} to leave it unchanged */
        @Nullable Integer select(Map<String, String> state);
    }

    /**
     * Installs or clears ({@code null}) the model selector for {@code allium:<id>}. It runs whenever
     * Allium creates the item or writes its state.
     */
    public void setModelSelector(String alliumItemId, @Nullable ModelSelector selector) {
        String id = alliumItemId.trim().toLowerCase(Locale.ROOT);
        if (selector == null) {
            modelSelectors.remove(id);
        } else {
            modelSelectors.put(id, selector);
        }
    }

    public void setCoreToolModels(AssetManifest manifest) {
        Map<String, AssetManifest.Tool> tools = new LinkedHashMap<>();
        for (AssetManifest.Tool tool : manifest.tools()) {
            if (tool.usesItemModel()) {
                tools.put(tool.id(), tool);
            }
        }
        coreToolModels = Map.copyOf(tools);
    }

    /**
     * Re-applies the installed model selector to a built-in item's current state, for stacks whose
     * model went stale without a state write. Returns whether the stack changed. Model data is a
     * visual only and is not part of the signed state.
     */
    public boolean refreshModelSelection(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        ItemMeta meta = stack.getItemMeta();
        PersistentDataContainer pdc = meta == null ? null : meta.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        ProviderKey appearance = storedAppearanceForStateEdit(pdc);
        String behavior = pdc.get(KEY_BEHAVIOR_ID, PersistentDataType.STRING);
        if (!applyModelSelection(stack.getType(), meta, appearance, behavior, extractStateMap(pdc))) {
            return false;
        }
        return stack.setItemMeta(meta);
    }

    private boolean applyModelSelection(Material material, ItemMeta meta, @Nullable ProviderKey appearance, @Nullable String behavior,
                                        Map<String, String> state) {
        if (appearance == null) return false;
        String id = appearance.isAllium() ? appearance.id()
                : behavior != null && behavior.startsWith("allium:") ? behavior.substring("allium:".length()) : "";
        AssetManifest.Tool core = coreToolModels.get(id);
        if (core != null && !material.getKey().getKey().equals(core.carrier())) core = null;
        NamespacedKey current = core == null ? null : ItemModelComponent.get(meta);
        boolean legacy = core != null && usesCoreModel(core, appearance, current);
        if (core != null ? !legacy : !appearance.isAllium()) return false;

        ModelSelector selector = modelSelectors.get(id);
        Integer value = selector == null ? null : selector.select(Collections.unmodifiableMap(state));
        if (selector == null && core != null) {
            value = core.defaultState().customModelData();
        }
        if (value == null) return false;

        boolean changed = false;
        if (core != null && ItemModelComponent.supported()) {
            for (AssetManifest.State candidate : core.states()) {
                if (candidate.customModelData() != value) continue;
                NamespacedKey next = NamespacedKey.fromString(candidate.itemModel());
                if (!Objects.equals(current, next)) {
                    ItemModelComponent.set(meta, next);
                    changed = true;
                }
                break;
            }
        }
        if (meta.hasCustomModelData() && meta.getCustomModelData() == value) return changed;
        meta.setCustomModelData(value);
        return true;
    }

    private static boolean usesCoreModel(AssetManifest.Tool tool, ProviderKey appearance, @Nullable NamespacedKey model) {
        String key = model == null ? appearance.asString() : model.toString();
        if (appearance.isAllium() && (model == null || key.equals(appearance.asString()))) return true;
        for (AssetManifest.State state : tool.states()) {
            if (state.matchesItemModel(key)) return true;
        }
        return false;
    }

    public void registerSignedBehavior(String behaviorId) {
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalized != null) {
            signedBehaviors.add(normalized);
        }
    }

    /**
     * True when new stacks of this behavior are stamped with an instance UUID and MAC:
     * every privileged behavior, plus non-privileged behaviors registered as signed.
     */
    public boolean isSignedBehavior(@Nullable String behaviorId) {
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        return normalized != null && (privilegedBehaviors.contains(normalized) || signedBehaviors.contains(normalized));
    }

    public boolean isStackableSignedBehavior(String behaviorId) {
        return stackableSignedBehaviors.contains(behaviorId);
    }

    public Optional<AlliumItemDefinition> getAlliumItem(String id) {
        if (id == null) return Optional.empty();
        return Optional.ofNullable(alliumDefinitions.get(id.trim().toLowerCase(Locale.ROOT)));
    }

    /**
     * Binds an external or Allium appearance (e.g. {@code nexo:mob_disarmer}) to a canonical
     * Allium behavior ID (e.g. {@code allium:mob_disarmer}).
     */
    public void bindAppearanceToBehavior(ProviderKey appearance, String behaviorId) {
        Objects.requireNonNull(appearance, "appearance");
        String normalizedBehavior = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalizedBehavior == null) {
            throw new IllegalArgumentException("behaviorId must not be null or blank");
        }
        appearanceToBehavior.put(appearance, normalizedBehavior);
    }

    /**
     * Configures the preferred visual appearance for a canonical behavior ID.
     */
    public void setPreferredAppearanceForBehavior(String behaviorId, ProviderKey appearance) {
        String normalizedBehavior = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalizedBehavior == null) {
            throw new IllegalArgumentException("behaviorId must not be null or blank");
        }
        Objects.requireNonNull(appearance, "appearance");
        behaviorPreferredAppearance.put(normalizedBehavior, appearance);
        appearanceToBehavior.put(appearance, normalizedBehavior);
    }

    public Optional<String> resolveBoundBehaviorId(ProviderKey appearance) {
        if (appearance == null) return Optional.empty();
        return Optional.ofNullable(appearanceToBehavior.get(appearance));
    }

    public void hideFromGive(String id) {
        internalItems.add(id);
    }

    public boolean hiddenFromGive(ProviderKey key) {
        ProviderKey canonical = canonicalItemKey(key, false);
        return canonical.isAllium() && internalItems.contains(canonical.id());
    }

    /** References are alternate spellings for the existing signed Allium item, not new providers. */
    public synchronized void registerAddonReferences(String namespace, String id, Collection<String> aliases) {
        AlliumItemDefinition definition = alliumDefinitions.get(id);
        if (definition == null || !definition.behaviorId().equals(namespace + ":" + id)) {
            throw new IllegalArgumentException("Item does not belong to addon " + namespace + ": " + id);
        }
        if (!namespace.matches("[a-z0-9_.-]+") || RESERVED_NAMESPACES.contains(namespace) || providers.containsKey(namespace)) {
            throw new IllegalArgumentException("Reserved or invalid addon item namespace: " + namespace);
        }
        if (addonReferences.containsKey(id)) {
            throw new IllegalArgumentException("References already registered for " + namespace + ":" + id);
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : aliases) {
            String alias = raw.trim().toLowerCase(Locale.ROOT);
            if (!alias.matches("[a-z_][a-z0-9_.-]{0,47}") || Material.matchMaterial(alias) != null
                    || addonAliasIds.containsKey(alias)) {
                throw new IllegalArgumentException("Invalid or occupied item alias: " + raw);
            }
            normalized.add(alias);
        }
        addonReferences.put(id, new AddonReferences(ProviderKey.of(namespace, id), Set.copyOf(normalized)));
        normalized.forEach(alias -> addonAliasIds.put(alias, id));
    }

    public boolean hasAddonItemNamespace(String namespace) {
        return addonReferences.values().stream().anyMatch(ref -> ref.preferred().provider().equals(namespace));
    }

    public ProviderKey canonicalItemKey(ProviderKey key, boolean allowBareAlias) {
        if (key.isAllium()) return key;
        if (key.isVanilla()) {
            String id = allowBareAlias ? addonAliasIds.get(key.id()) : null;
            return id == null ? key : ProviderKey.allium(id);
        }
        String id = key.id().toLowerCase(Locale.ROOT);
        AddonReferences references = addonReferences.get(id);
        return references != null && references.preferred().provider().equals(key.provider()) ? ProviderKey.allium(id) : key;
    }

    public ProviderKey publicItemKey(ProviderKey canonical) {
        AddonReferences references = canonical.isAllium() ? addonReferences.get(canonical.id()) : null;
        return references == null ? canonical : references.preferred();
    }

    public List<String> completionIds() {
        return alliumDefinitions.keySet().stream().filter(id -> !internalItems.contains(id))
                .flatMap(id -> {
                    AddonReferences references = addonReferences.get(id);
                    return references == null ? Stream.of("allium:" + id)
                            : Stream.concat(Stream.of(references.preferred().asString()), references.aliases().stream());
                }).sorted().toList();
    }

    /** Snapshot of registered appearance bindings for startup provider diagnostics. */
    public Map<ProviderKey, String> appearanceBindings() {
        return Map.copyOf(appearanceToBehavior);
    }

    /**
     * Parses a canonical reference string into an {@link ItemRef}, applying any registered
     * behavior binding and default state for that item.
     */
    public ItemRef parseRef(String rawReference) {
        return parseRef(rawReference, false);
    }

    public ItemRef parseRef(String rawReference, boolean allowDeprecatedCe) {
        ProviderKey key = ProviderKey.parse(rawReference, allowDeprecatedCe, this::warnDiagnosticOnce);
        return refForKey(canonicalItemKey(key, !rawReference.contains(":")));
    }

    public ItemRef refForKey(ProviderKey key) {
        Objects.requireNonNull(key, "key");
        key = canonicalItemKey(key, false);
        String boundBehavior = appearanceToBehavior.get(key);
        Map<String, String> defaultState = Collections.emptyMap();

        if (key.isAllium()) {
            AlliumItemDefinition def = alliumDefinitions.get(key.id());
            if (def != null) {
                if (boundBehavior == null) {
                    boundBehavior = def.behaviorId();
                }
                defaultState = def.defaultState();
            } else if (boundBehavior == null) {
                boundBehavior = key.asString();
            }
        } else if (boundBehavior != null) {
            AlliumItemDefinition def = definitionForBehavior(boundBehavior);
            if (def != null) {
                defaultState = def.defaultState();
            }
        }

        return new ItemRef(key, boundBehavior, 1, defaultState);
    }

    /**
     * Creates an {@link ItemStack} for a canonical behavior ID using its preferred
     * configured appearance provider (or {@code allium:<id>} by default).
     */
    public ResolutionResult createForBehavior(String behaviorId, int amount) {
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalized == null) {
            throw new IllegalArgumentException("behaviorId must not be null or blank");
        }
        ProviderKey preferred = behaviorPreferredAppearance.getOrDefault(
                normalized,
                ProviderKey.parse(normalized)
        );
        ItemRef ref = refForKey(preferred).withBehaviorId(normalized).withAmount(amount);
        return create(ref);
    }

    /**
     * Creates an {@link ItemStack} for the given {@link ItemRef}, checking provider readiness
     * and stamping authoritative PDC identity, schema version, behavior ID, HMAC signature
     * (including canonical sorted state when privileged), and state metadata.
     */
    public ResolutionResult create(ItemRef ref) {
        return createInternal(ref, null, true, false);
    }

    /**
     * @param useAppearanceBinding when the ref names no behavior, fall back to the behavior bound
     *                             to its appearance. Refreshes pass {@code false} so they can
     *                             never mint behavior the source stack did not have.
     * @param preserveSignature    sign the new stack even when its behavior does not require it,
     *                             because the source stack carried a verified MAC
     */
    private ResolutionResult createInternal(
            ItemRef ref,
            @Nullable String preservedInstanceUuid,
            boolean useAppearanceBinding,
            boolean preserveSignature
    ) {
        Objects.requireNonNull(ref, "ref");
        ProviderKey appearance = canonicalItemKey(ref.appearance(), false);
        ItemProviderAdapter adapter = providers.get(appearance.provider());

        if (adapter == null || adapter.status() == ProviderStatus.ABSENT) {
            return ResolutionResult.providerAbsent(
                    appearance,
                    "Item provider '" + appearance.provider() + "' is not installed or enabled");
        }

        if (adapter.status() == ProviderStatus.LOADING) {
            return ResolutionResult.providerLoading(
                    appearance,
                    "Item provider '" + appearance.provider() + "' is still loading its item registry");
        }

        if (adapter.status() == ProviderStatus.FAILED) {
            return ResolutionResult.providerFailed(
                    appearance,
                    "Item provider '" + appearance.provider() + "' failed to initialize");
        }

        ResolutionResult baseResult = adapter.createItem(appearance.id());
        if (!baseResult.isResolved()) {
            return baseResult;
        }

        ItemStack stack = baseResult.itemStack().orElseThrow();
        if (stack.getType() == Material.AIR || stack.getType().isAir()) {
            return ResolutionResult.unknownId(appearance, "Provider returned AIR for " + appearance);
        }

        stack.setAmount(ref.amount());

        String effectiveBehaviorId = ref.behaviorId()
                .orElseGet(() -> useAppearanceBinding ? appearanceToBehavior.get(appearance) : null);
        Map<String, String> mergedState = new LinkedHashMap<>();
        AlliumItemDefinition stateDefinition = effectiveBehaviorId == null ? null : definitionForBehavior(effectiveBehaviorId);
        if (stateDefinition != null) {
            mergedState.putAll(stateDefinition.defaultState());
        }
        mergedState.putAll(ref.stateData());

        stampMetadata(stack, ref.schemaVersion(), appearance, effectiveBehaviorId, mergedState,
                preservedInstanceUuid, preserveSignature);
        Consumer<ItemStack> decoration = appearance.isAllium() ? decorations.get(appearance.id()) : null;
        if (decoration != null) decoration.accept(stack);
        return ResolutionResult.resolved(appearance, stack);
    }

    /**
     * Stamps an Allium identity onto an existing stack in place, keeping everything else it carries
     * (material, enchantments, damage, name, lore, repair cost). Legacy imports use it so a
     * player's enchanted tool stays theirs. The stack is signed like a new one of that behavior.
     *
     * @return false, and the stack untouched, when it already carries an Allium behavior
     */
    /**
     * Enables an explicit time-limited window during which privileged legacy items
     * may be adopted at runtime. Every adoption during this window is logged for audit.
     *
     * @param durationMillis duration in milliseconds; <= 0 disables the window
     */
    public void enablePrivilegedAdoptionWindow(long durationMillis) {
        if (durationMillis <= 0L) {
            this.privilegedAdoptionWindowUntilEpochMillis = 0L;
        } else {
            this.privilegedAdoptionWindowUntilEpochMillis = System.currentTimeMillis() + durationMillis;
        }
    }

    public void disablePrivilegedAdoptionWindow() {
        this.privilegedAdoptionWindowUntilEpochMillis = 0L;
    }

    public boolean isPrivilegedAdoptionAllowed() {
        return System.currentTimeMillis() < privilegedAdoptionWindowUntilEpochMillis;
    }

    public long privilegedAdoptionWindowRemainingMillis() {
        long rem = privilegedAdoptionWindowUntilEpochMillis - System.currentTimeMillis();
        return Math.max(0L, rem);
    }

    /**
     * Stamps an Allium identity onto an existing stack in place, keeping everything else it carries
     * (material, enchantments, damage, name, lore, repair cost). Legacy imports use it so a
     * player's enchanted tool stays theirs.
     *
     * <p>Runtime in-place adoption is allowed freely for non-privileged behaviors. Privileged legacy
     * items may be adopted only by the offline importer ({@code offlineImport = true}) or during an
     * explicit active time-limited adoption window ({@link #isPrivilegedAdoptionAllowed()}).
     *
     * @return false, and the stack untouched, when it already carries an Allium behavior or when
     *         privileged adoption is disallowed
     */
    public boolean adopt(ItemStack stack, ProviderKey appearance, String behaviorId, Map<String, String> state) {
        return adopt(stack, appearance, behaviorId, state, false);
    }

    /** Adopts a stack whose legacy identity has already been checked by the caller. */
    public boolean adoptLegacy(ItemStack stack, ProviderKey fallback, String behaviorId, Map<String, String> state) {
        ItemRef before = identify(stack).orElse(null);
        ItemMeta meta = stack.getItemMeta();
        if (before == null || meta == null) return false;
        ProviderKey appearance = before.appearance();
        if (appearance.isVanilla()) {
            appearance = fallback;
            ItemProviderAdapter nexo = providers.get(ProviderKey.NEXO);
            String legacyId = meta.getPersistentDataContainer().get(KEY_LEGACY_NEXO_ID, PersistentDataType.STRING);
            if (legacyId != null && (nexo == null || nexo.status() != ProviderStatus.READY)) {
                // Keep the same signed appearance after Nexo starts recognizing its old ID.
                try {
                    appearance = ProviderKey.of(ProviderKey.NEXO, legacyId);
                } catch (IllegalArgumentException ignored) {
                    // A malformed vendor tag is not an appearance ID.
                }
            }
        }
        return adopt(stack, appearance, behaviorId, state);
    }

    public boolean adopt(ItemStack stack, ProviderKey appearance, String behaviorId, Map<String, String> state, boolean offlineImport) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(appearance, "appearance");
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalized == null) {
            throw new IllegalArgumentException("behaviorId must not be null or blank");
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc.has(KEY_BEHAVIOR_ID, PersistentDataType.STRING) || pdc.has(KEY_SIGNATURE, PersistentDataType.STRING)) {
            return false;
        }
        boolean privileged = isPrivilegedBehavior(normalized);
        if (privileged && !offlineImport && !isPrivilegedAdoptionAllowed()) {
            warnDiagnosticOnce("Refusing runtime adoption of privileged behavior '" + normalized
                    + "': privileged items require the offline importer or an active adoption window.");
            return false;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        AlliumItemDefinition definition = definitionForBehavior(normalized);
        if (definition != null) {
            merged.putAll(definition.defaultState());
        }
        merged.putAll(state);
        if (!stampMetadata(stack, ItemRef.CURRENT_SCHEMA_VERSION, appearance, normalized, merged, null, false)) {
            return false;
        }
        if (privileged) {
            diagnosticLogger.accept("ADOPTED PRIVILEGED ITEM: behavior='" + normalized + "', appearance=" + appearance
                    + (offlineImport ? " (offline importer)" : " (active adoption window)")
                    + " for " + stack.getType());
        }
        return true;
    }

    /**
     * Identifies an {@link ItemStack} as a canonical {@link ItemRef}.
     *
     * <p>Enforces:
     * <ul>
     *   <li>Display name, lore, and CustomModelData alone never grant item identity or behavior.</li>
     *   <li>External provider adapters are queried via {@link ItemProviderAdapter#identifyItemId(ItemStack)}.
     *       If an external provider's native API and Allium's PDC stamp disagree, an explicit diagnostic
     *       is logged and the ready provider's native API is authoritative for appearance.</li>
     *   <li>Privileged behaviors require a valid keyed HMAC-SHA256 signature over
     *       {@code (provider, itemId, behaviorId, instanceUuid, canonicalState)}; unsigned,
     *       unknown-key, or tampered items resolve as plain vanilla items of their carrier material
     *       and log a diagnostic (with a loud diagnostic for unknown key IDs).</li>
     * </ul>
     */
    public Optional<ItemRef> identify(@Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return Optional.empty();
        }

        String vanillaId = stack.getType().name().toLowerCase(Locale.ROOT);
        ProviderKey plainVanillaKey = ProviderKey.minecraft(vanillaId);

        int schemaVersion = ItemRef.CURRENT_SCHEMA_VERSION;
        ProviderKey pdcAppearance = null;
        String behaviorId = null;
        String instanceUuid = null;
        String signature = null;
        Map<String, String> state = new LinkedHashMap<>();

        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc != null) {
                Integer storedSchema = pdc.get(KEY_SCHEMA_VERSION, PersistentDataType.INTEGER);
                if (storedSchema != null && storedSchema >= 1 && storedSchema <= ItemRef.CURRENT_SCHEMA_VERSION) {
                    schemaVersion = storedSchema;
                }
                String storedProvider = pdc.get(KEY_PROVIDER, PersistentDataType.STRING);
                String storedId = pdc.get(KEY_ITEM_ID, PersistentDataType.STRING);
                if (storedProvider != null && !storedProvider.isBlank()
                        && storedId != null && !storedId.isBlank()) {
                    try {
                        pdcAppearance = ProviderKey.of(storedProvider, storedId);
                    } catch (IllegalArgumentException ignored) {
                        pdcAppearance = null;
                    }
                }
                String storedBehavior = pdc.get(KEY_BEHAVIOR_ID, PersistentDataType.STRING);
                if (storedBehavior != null && !storedBehavior.isBlank()) {
                    behaviorId = ItemRef.normalizeBehaviorId(storedBehavior);
                }
                instanceUuid = pdc.get(KEY_INSTANCE_UUID, PersistentDataType.STRING);
                signature = pdc.get(KEY_SIGNATURE, PersistentDataType.STRING);
                state.putAll(extractStateMap(pdc));
            }
        }

        // Query external provider adapters using their native item-ID APIs
        Set<ProviderKey> nativeAppearances = new java.util.TreeSet<>(java.util.Comparator.comparing(ProviderKey::asString));
        for (ItemProviderAdapter adapter : providers.values()) {
            String pName = adapter.providerName();
            if (ProviderKey.MINECRAFT.equals(pName) || ProviderKey.ALLIUM.equals(pName)) {
                continue;
            }
            if (adapter.status() == ProviderStatus.READY) {
                Optional<String> externalId = adapter.identifyItemId(stack);
                if (externalId.isPresent() && !externalId.get().isBlank()) {
                    try {
                        nativeAppearances.add(ProviderKey.of(pName, externalId.get()));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }

        ProviderKey nativeAppearance = null;
        if (pdcAppearance != null && nativeAppearances.contains(pdcAppearance)) {
            // A provider's native API confirms this exact stamped appearance. Other providers
            // may still recognize legacy conversion tags; map iteration order is not authority.
            nativeAppearance = pdcAppearance;
            if (nativeAppearances.size() > 1) {
                warnDiagnosticOnce("Multiple native provider identities " + nativeAppearances
                        + "; choosing API-confirmed Allium stamp '" + pdcAppearance + "'. Signature verification still applies.");
            }
        } else if (nativeAppearances.size() == 1) {
            nativeAppearance = nativeAppearances.iterator().next();
        } else if (nativeAppearances.size() > 1) {
            warnDiagnosticOnce("Ambiguous native provider identities " + nativeAppearances
                    + " without an API-confirmed Allium stamp; refusing item/behavior matching. Metadata was preserved.");
            return Optional.empty();
        }

        ProviderKey appearance;
        if (nativeAppearance != null) {
            if (pdcAppearance != null && !pdcAppearance.equals(nativeAppearance)) {
                warnDiagnosticOnce("Identity mismatch on item stack: provider API reported '"
                        + nativeAppearance + "' while Allium PDC stamp reported '" + pdcAppearance
                        + "'; resolving appearance to authoritative provider API '" + nativeAppearance + "'.");
                // If an unprivileged behavior was bound only to the old PDC appearance, re-resolve for nativeAppearance
                if (behaviorId != null && !isPrivilegedBehavior(behaviorId) && signature == null) {
                    behaviorId = appearanceToBehavior.get(nativeAppearance);
                }
            }
            appearance = nativeAppearance;
        } else if (pdcAppearance != null) {
            if (pdcAppearance.isVanilla() && !pdcAppearance.equals(plainVanillaKey)) {
                warnDiagnosticOnce("Identity mismatch on item stack: Allium PDC stamp reported '"
                        + pdcAppearance + "' on carrier '" + plainVanillaKey + "'; resolving as plain " + plainVanillaKey + ".");
                return Optional.of(new ItemRef(
                        ItemRef.CURRENT_SCHEMA_VERSION,
                        plainVanillaKey,
                        null,
                        stack.getAmount(),
                        Collections.emptyMap()
                ));
            }
            ItemProviderAdapter claimedAdapter = providers.get(pdcAppearance.provider());
            if (!pdcAppearance.isVanilla()
                    && !pdcAppearance.isAllium()
                    && claimedAdapter != null
                    && claimedAdapter.status() == ProviderStatus.READY
                    && claimedAdapter.hasAuthoritativeNativeIdCheck()) {
                warnDiagnosticOnce("Identity mismatch on item stack: Allium PDC stamp reported '"
                        + pdcAppearance + "' but ready provider '" + pdcAppearance.provider()
                        + "' did not recognize the stack; resolving as plain " + plainVanillaKey + ".");
                return Optional.of(new ItemRef(
                        ItemRef.CURRENT_SCHEMA_VERSION,
                        plainVanillaKey,
                        null,
                        stack.getAmount(),
                        Collections.emptyMap()
                ));
            }
            appearance = pdcAppearance;
        } else {
            appearance = plainVanillaKey;
        }

        if (behaviorId == null && !appearance.isVanilla()) {
            behaviorId = appearanceToBehavior.get(appearance);
        }

        // Verify signature whenever a privileged behavior is claimed OR a signature is present
        boolean privileged = isPrivilegedBehavior(behaviorId);
        if (privileged || signature != null) {
            ItemHmacSigner.VerificationOutcome outcome = behaviorId == null
                    ? new ItemHmacSigner.VerificationOutcome(ItemHmacSigner.VerificationStatus.MISSING, null)
                    : hmacSigner.verifyDetailed(
                            appearance.provider(),
                            appearance.id(),
                            behaviorId,
                            instanceUuid,
                            state,
                            signature
                    );
            if (!outcome.isValid()) {
                if (outcome.status() == ItemHmacSigner.VerificationStatus.UNKNOWN_KEY_ID) {
                    warnDiagnosticOnce("CRITICAL HMAC KEY MISMATCH: Item claiming behavior '" + behaviorId
                            + "' on appearance '" + appearance + "' is signed with unknown key ID '"
                            + outcome.keyId() + "' (active/retired key IDs: " + hmacSigner.keyIds()
                            + "). If you rotated keys or migrated servers, add 'retired="
                            + outcome.keyId() + ":<hexSecret>' to plugins/Allium/.item-hmac-secret; resolving as plain "
                            + plainVanillaKey);
                } else if (outcome.status() == ItemHmacSigner.VerificationStatus.UNSUPPORTED_VERSION) {
                    warnDiagnosticOnce("Rejected legacy/unsupported item signature format for '" + behaviorId
                            + "'. Preserve the item and keyring for explicit trusted migration; automatic re-signing is disabled.");
                } else {
                    String reason = outcome.status() == ItemHmacSigner.VerificationStatus.MISSING
                            ? "missing signature"
                            : "invalid/tampered signature or state";
                    warnDiagnosticOnce("Rejected item claiming behavior '" + behaviorId
                            + "' on appearance '" + appearance + "' (" + reason + "); resolving as plain " + plainVanillaKey);
                }
                return Optional.of(new ItemRef(
                        ItemRef.CURRENT_SCHEMA_VERSION,
                        plainVanillaKey,
                        null,
                        stack.getAmount(),
                        Collections.emptyMap()
                ));
            }
        }

        return Optional.of(new ItemRef(schemaVersion, appearance, behaviorId, stack.getAmount(), state));
    }

    /**
     * Reads legacy {@code allium:custom_item_id} and {@code alliumcards} PDC tags
     * (strictly read-only for the data/world importer).
     */
    public LegacyItemMetadata readLegacyMetadata(@Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return LegacyItemMetadata.EMPTY;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.getPersistentDataContainer() == null) {
            return LegacyItemMetadata.EMPTY;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String legacyCustomId = pdc.get(KEY_LEGACY_CUSTOM_ITEM_ID, PersistentDataType.STRING);
        Optional<String> customIdOpt = (legacyCustomId != null && !legacyCustomId.isBlank())
                ? Optional.of(legacyCustomId.trim())
                : Optional.empty();

        Map<String, String> cardsTags = new LinkedHashMap<>();
        for (NamespacedKey key : pdc.getKeys()) {
            if (LEGACY_CARDS_NAMESPACE.equals(key.getNamespace())) {
                String val = pdc.get(key, PersistentDataType.STRING);
                if (val != null) {
                    cardsTags.put(key.getKey(), val);
                }
            } else if (NAMESPACE.equals(key.getNamespace()) && key.getKey().startsWith(LEGACY_CARDS_NAMESPACE)) {
                String val = pdc.get(key, PersistentDataType.STRING);
                if (val != null) {
                    cardsTags.put(key.getKey(), val);
                }
            }
        }

        if (customIdOpt.isEmpty() && cardsTags.isEmpty()) {
            return LegacyItemMetadata.EMPTY;
        }
        return new LegacyItemMetadata(customIdOpt, cardsTags);
    }

    /**
     * Returns the authoritative Allium behavior ID (e.g. {@code "allium:mob_disarmer"})
     * for the given stack, regardless of which appearance provider supplied its model.
     */
    public Optional<String> identifyBehavior(@Nullable ItemStack stack) {
        return identify(stack).flatMap(ItemRef::behaviorId);
    }

    /**
     * Reads the instance UUID stored in the item's PDC, if present.
     */
    public Optional<String> instanceUuid(@Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String uuid = pdc.get(KEY_INSTANCE_UUID, PersistentDataType.STRING);
        return (uuid == null || uuid.isBlank()) ? Optional.empty() : Optional.of(uuid);
    }

    /**
     * Returns true if {@code stack} carries an identified Allium custom item identity
     * (either a registered behavior ID or a custom external provider appearance).
     */
    public boolean isCustomItem(@Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return false;
        }
        return identify(stack)
                .map(ref -> ref.behaviorId().isPresent() || !ref.appearance().isVanilla())
                .orElse(false);
    }

    /**
     * Strictly checks whether {@code stack} matches {@code target}.
     */
    public boolean matches(@Nullable ItemStack stack, ItemRef target) {
        Objects.requireNonNull(target, "target");
        Optional<ItemRef> identifiedOpt = identify(stack);
        if (identifiedOpt.isEmpty()) {
            return false;
        }
        ItemRef actual = identifiedOpt.get();
        if (!actual.appearance().equals(target.appearance())) {
            return false;
        }
        if (target.behaviorId().isPresent() && !target.behaviorId().equals(actual.behaviorId())) {
            return false;
        }
        for (Map.Entry<String, String> reqState : target.stateData().entrySet()) {
            String actualVal = actual.stateData().get(reqState.getKey());
            if (!Objects.equals(reqState.getValue(), actualVal)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks whether {@code stack} carries the given canonical behavior ID,
     * matching across all bound appearance providers.
     */
    public boolean matchesBehavior(@Nullable ItemStack stack, String expectedBehaviorId) {
        String normalized = ItemRef.normalizeBehaviorId(expectedBehaviorId);
        if (normalized == null) {
            return false;
        }
        return identifyBehavior(stack).map(normalized::equals).orElse(false);
    }

    /**
     * Reads a persisted state value (e.g. {@code "charges"}) from the stack's server-owned PDC.
     */
    public Optional<String> getState(@Nullable ItemStack stack, String stateKey) {
        if (stack == null || stateKey == null || stateKey.isBlank()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.getPersistentDataContainer() == null) {
            return Optional.empty();
        }
        NamespacedKey key = new NamespacedKey(NAMESPACE, STATE_KEY_PREFIX + stateKey.trim().toLowerCase(Locale.ROOT));
        return Optional.ofNullable(meta.getPersistentDataContainer().get(key, PersistentDataType.STRING));
    }

    /**
     * Updates a persisted state value (e.g. {@code "charges"}) in the stack's server-owned PDC
     * and re-signs the HMAC signature if the item is privileged or signed. Such items must
     * verify before any metadata is changed; rejected items are left untouched.
     */
    public void setState(ItemStack stack, String stateKey, String value) {
        Objects.requireNonNull(stateKey, "stateKey");
        Objects.requireNonNull(value, "value");
        updateState(stack, Map.of(stateKey, value));
    }

    /**
     * Applies several state values in one metadata write with at most one re-signature.
     * Privileged or signed stacks first verify their original identity and state; on rejection
     * nothing is written and {@code false} is returned. Unsigned non-privileged stacks are
     * written directly.
     *
     * @return {@code true} when every value was written (or {@code changes} is empty)
     */
    public boolean updateState(ItemStack stack, Map<String, String> changes) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(changes, "changes");
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> change : changes.entrySet()) {
            String stateKey = Objects.requireNonNull(change.getKey(), "stateKey").trim().toLowerCase(Locale.ROOT);
            if (stateKey.isEmpty()) {
                throw new IllegalArgumentException("stateKey must not be blank");
            }
            normalized.put(stateKey, Objects.requireNonNull(change.getValue(), "value for " + stateKey));
        }
        if (normalized.isEmpty()) {
            return true;
        }
        if (FaultInjection.trip(FaultInjection.ITEM_STATE_WRITE)) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        ProviderKey storedAppearance = storedAppearanceForStateEdit(pdc);
        String storedBehavior = ItemRef.normalizeBehaviorId(pdc.get(KEY_BEHAVIOR_ID, PersistentDataType.STRING));
        if (storedBehavior == null && storedAppearance != null) {
            storedBehavior = appearanceToBehavior.get(storedAppearance);
        }
        String existingSig = pdc.get(KEY_SIGNATURE, PersistentDataType.STRING);
        String newSig = null;
        if (isPrivilegedBehavior(storedBehavior) || existingSig != null) {
            String instanceUuid = pdc.get(KEY_INSTANCE_UUID, PersistentDataType.STRING);
            if (storedAppearance == null || storedBehavior == null
                    || instanceUuid == null || instanceUuid.isBlank()) {
                return false;
            }

            // identify verifies the original state and the authoritative native provider identity.
            // Rejection returns a plain vanilla reference, so presence alone is not proof of trust.
            ItemRef verified = identify(stack).orElse(null);
            if (verified == null || !storedAppearance.equals(verified.appearance())
                    || !Optional.of(storedBehavior).equals(verified.behaviorId())) {
                return false;
            }
            Map<String, String> updatedState = new LinkedHashMap<>(verified.stateData());
            updatedState.putAll(normalized);
            newSig = hmacSigner.sign(
                    verified.appearance().provider(),
                    verified.appearance().id(),
                    storedBehavior,
                    instanceUuid,
                    updatedState
            );
        }

        for (Map.Entry<String, String> change : normalized.entrySet()) {
            pdc.set(new NamespacedKey(NAMESPACE, STATE_KEY_PREFIX + change.getKey()), PersistentDataType.STRING, change.getValue());
        }
        if (newSig != null) {
            pdc.set(KEY_SIGNATURE, PersistentDataType.STRING, newSig);
        }
        applyModelSelection(stack.getType(), meta, storedAppearance, storedBehavior, extractStateMap(pdc));
        stack.setItemMeta(meta);
        return true;
    }

    @Nullable
    private static ProviderKey storedAppearanceForStateEdit(PersistentDataContainer pdc) {
        String provider = pdc.get(KEY_PROVIDER, PersistentDataType.STRING);
        String id = pdc.get(KEY_ITEM_ID, PersistentDataType.STRING);
        if (provider == null || provider.isBlank() || id == null || id.isBlank()) {
            return null;
        }
        try {
            return ProviderKey.of(provider, id);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /**
     * Stamps and signs an explicit admin-bound behavior (such as a powertool) onto an existing
     * stack in place while keeping its visual metadata (name, lore, enchantments, damage, external
     * provider tags). Existing {@code state_*} keys are replaced by {@code stateData}.
     */
    public boolean bindSignedBehavior(ItemStack stack, String behaviorId, Map<String, String> stateData) {
        Objects.requireNonNull(stack, "stack");
        String normalized = ItemRef.normalizeBehaviorId(behaviorId);
        if (normalized == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String existingUuid = pdc.get(KEY_INSTANCE_UUID, PersistentDataType.STRING);
        // Determine authoritative appearance: native external provider if present, else vanilla carrier.
        ProviderKey appearance = ProviderKey.minecraft(stack.getType().name().toLowerCase(Locale.ROOT));
        for (ItemProviderAdapter adapter : providers.values()) {
            String pName = adapter.providerName();
            if (ProviderKey.MINECRAFT.equals(pName) || ProviderKey.ALLIUM.equals(pName)) {
                continue;
            }
            if (adapter.status() == ProviderStatus.READY) {
                Optional<String> externalId = adapter.identifyItemId(stack);
                if (externalId.isPresent() && !externalId.get().isBlank()) {
                    try {
                        appearance = ProviderKey.of(pName, externalId.get());
                        break;
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }
        // Clear stale state_* keys before writing new state
        for (NamespacedKey key : new java.util.ArrayList<>(pdc.getKeys())) {
            if (NAMESPACE.equals(key.getNamespace()) && key.getKey().startsWith(STATE_KEY_PREFIX)) {
                pdc.remove(key);
            }
        }
        stack.setItemMeta(meta);
        Map<String, String> normalizedState = new LinkedHashMap<>();
        if (stateData != null) {
            stateData.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    normalizedState.put(k.trim().toLowerCase(Locale.ROOT), v);
                }
            });
        }
        stampMetadata(stack, ItemRef.CURRENT_SCHEMA_VERSION, appearance, normalized, normalizedState, existingUuid, true);
        return true;
    }

    /**
     * Removes Allium behavior/identity/state/signature PDC keys from a stack while leaving its
     * material, display name, lore, enchantments, and external provider tags untouched.
     */
    public boolean clearSignedBehavior(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta.getPersistentDataContainer() == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        boolean hadAny = pdc.has(KEY_BEHAVIOR_ID, PersistentDataType.STRING)
                || pdc.has(KEY_SIGNATURE, PersistentDataType.STRING);
        pdc.remove(KEY_SCHEMA_VERSION);
        pdc.remove(KEY_PROVIDER);
        pdc.remove(KEY_ITEM_ID);
        pdc.remove(KEY_BEHAVIOR_ID);
        pdc.remove(KEY_INSTANCE_UUID);
        pdc.remove(KEY_SIGNATURE);
        for (NamespacedKey key : new java.util.ArrayList<>(pdc.getKeys())) {
            if (NAMESPACE.equals(key.getNamespace()) && key.getKey().startsWith(STATE_KEY_PREFIX)) {
                pdc.remove(key);
                hadAny = true;
            }
        }
        stack.setItemMeta(meta);
        return hadAny;
    }

    /**
     * Clones an {@link ItemStack} with a new stack size while preserving all provider,
     * behavior, signature, and state metadata.
     */
    public ItemStack cloneItem(ItemStack stack, int newAmount) {
        Objects.requireNonNull(stack, "stack");
        if (newAmount < 1) {
            throw new IllegalArgumentException("newAmount must be >= 1");
        }
        ItemStack copy = stack.clone();
        copy.setAmount(newAmount);
        return copy;
    }

    /**
     * Rebuilds an item's visual stack from {@code newAppearance} while preserving its
     * verified {@code behaviorId}, {@code instanceUuid} (re-signed for the new appearance),
     * stack size, and all persisted {@code allium:state_*} values. A source stack with a
     * verified MAC stays signed even when its behavior does not require one.
     *
     * <p>Returns {@link ResolutionStatus#REJECTED} without building anything when the source
     * stack carries Allium identity claims that fail verification, or when the refresh would
     * attach a privileged behavior that the source stack did not already have.
     */
    public ResolutionResult swapOrRefreshAppearance(ItemStack existingStack, ProviderKey newAppearance) {
        Objects.requireNonNull(existingStack, "existingStack");
        Objects.requireNonNull(newAppearance, "newAppearance");
        ItemRef current = identify(existingStack)
                .orElseThrow(() -> new IllegalArgumentException("Cannot refresh empty or AIR stack"));

        String existingInstanceUuid = null;
        String existingSignature = null;
        boolean claimsBehavior = false;
        ItemMeta meta = existingStack.getItemMeta();
        if (meta != null && meta.getPersistentDataContainer() != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            existingInstanceUuid = pdc.get(KEY_INSTANCE_UUID, PersistentDataType.STRING);
            existingSignature = pdc.get(KEY_SIGNATURE, PersistentDataType.STRING);
            claimsBehavior = pdc.has(KEY_BEHAVIOR_ID, PersistentDataType.STRING);
        }
        if ((existingSignature != null || claimsBehavior) && current.behaviorId().isEmpty()) {
            return ResolutionResult.rejected(newAppearance,
                    "Refusing to refresh a stack whose Allium identity failed verification");
        }

        // Only carry over bound behavior if the existing stack had a valid behavior or was non-vanilla
        String nextBehavior = current.behaviorId()
                .orElseGet(() -> current.appearance().isVanilla() ? null : appearanceToBehavior.get(newAppearance));
        if (current.behaviorId().isEmpty() && isPrivilegedBehavior(nextBehavior)) {
            return ResolutionResult.rejected(newAppearance,
                    "Refusing to attach privileged behavior '" + nextBehavior + "' through an appearance refresh");
        }

        ItemRef updatedRef = new ItemRef(
                current.schemaVersion(),
                newAppearance,
                nextBehavior,
                existingStack.getAmount(),
                current.stateData()
        );
        boolean verifiedSignature = existingSignature != null && current.behaviorId().isPresent();
        return createInternal(updatedRef, existingInstanceUuid, false, verifiedSignature);
    }

    private Map<String, String> extractStateMap(PersistentDataContainer pdc) {
        Map<String, String> state = new LinkedHashMap<>();
        for (NamespacedKey key : pdc.getKeys()) {
            if (NAMESPACE.equals(key.getNamespace()) && key.getKey().startsWith(STATE_KEY_PREFIX)) {
                String stateName = key.getKey().substring(STATE_KEY_PREFIX.length());
                if (stateName.isEmpty()) {
                    continue;
                }
                if (!pdc.has(key, PersistentDataType.STRING)) {
                    warnDiagnosticOnce("Item state tag " + key + " is not text; something outside Allium rewrote "
                            + "this item's data. It is read as text and its signature still decides trust.");
                }
                String val = stateValue(pdc, key);
                if (val != null) {
                    state.put(stateName, val);
                }
            }
        }
        return state;
    }

    /**
     * One state value as text. Allium writes state as text, but a client or plugin that round-trips
     * item data through SNBT turns {@code "true"}/{@code "false"} into byte tags and bare numbers
     * into numeric ones. Reading those back as the text they were, instead of throwing, keeps one
     * such item from failing every listener that identifies items; the signature over the state
     * still decides whether the item is trusted. Other tag types are skipped.
     */
    @Nullable
    static String stateValue(PersistentDataContainer pdc, NamespacedKey key) {
        if (pdc.has(key, PersistentDataType.STRING)) {
            return pdc.get(key, PersistentDataType.STRING);
        }
        if (pdc.has(key, PersistentDataType.BYTE)) {
            Byte value = pdc.get(key, PersistentDataType.BYTE);
            return value == null ? null : value == 0 ? "false" : value == 1 ? "true" : Byte.toString(value);
        }
        if (pdc.has(key, PersistentDataType.INTEGER)) {
            Integer value = pdc.get(key, PersistentDataType.INTEGER);
            return value == null ? null : Integer.toString(value);
        }
        if (pdc.has(key, PersistentDataType.LONG)) {
            Long value = pdc.get(key, PersistentDataType.LONG);
            return value == null ? null : Long.toString(value);
        }
        return null;
    }

    private boolean stampMetadata(
            ItemStack stack,
            int schemaVersion,
            ProviderKey appearance,
            @Nullable String behaviorId,
            Map<String, String> stateData,
            @Nullable String preservedInstanceUuid,
            boolean preserveSignature
    ) {
        if (appearance.isVanilla() && behaviorId == null && stateData.isEmpty()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(KEY_SCHEMA_VERSION, PersistentDataType.INTEGER, schemaVersion);
            if (!appearance.isVanilla() || behaviorId != null) {
                pdc.set(KEY_PROVIDER, PersistentDataType.STRING, appearance.provider());
                pdc.set(KEY_ITEM_ID, PersistentDataType.STRING, appearance.id());
            }
            for (Map.Entry<String, String> entry : stateData.entrySet()) {
                NamespacedKey stateKey = new NamespacedKey(NAMESPACE, STATE_KEY_PREFIX + entry.getKey());
                pdc.set(stateKey, PersistentDataType.STRING, entry.getValue());
            }
            if (behaviorId != null && !behaviorId.isBlank()) {
                pdc.set(KEY_BEHAVIOR_ID, PersistentDataType.STRING, behaviorId);
                if (isSignedBehavior(behaviorId) || preserveSignature) {
                    String instanceUuid = preservedInstanceUuid;
                    if (instanceUuid == null || instanceUuid.isBlank()) {
                        // Stateless commodities with the same appearance must stack across restarts.
                        instanceUuid = stackableSignedBehaviors.contains(behaviorId)
                                ? UUID.nameUUIDFromBytes(behaviorId.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString()
                                : UUID.randomUUID().toString();
                    }
                    String signature = hmacSigner.sign(
                            appearance.provider(),
                            appearance.id(),
                            behaviorId,
                            instanceUuid,
                            stateData
                    );
                    pdc.set(KEY_INSTANCE_UUID, PersistentDataType.STRING, instanceUuid);
                    pdc.set(KEY_SIGNATURE, PersistentDataType.STRING, signature);
                }
            }
        }
        applyModelSelection(stack.getType(), meta, appearance, behaviorId, stateData);
        return stack.setItemMeta(meta);
    }

    private void warnDiagnosticOnce(String message) {
        if (warnedDiagnostics.add(message)) {
            diagnosticLogger.accept(message);
        }
    }

    private final class VanillaItemProviderAdapter implements ItemProviderAdapter {

        @Override
        public String providerName() {
            return ProviderKey.MINECRAFT;
        }

        @Override
        public ProviderStatus status() {
            return ProviderStatus.READY;
        }

        @Override
        public ResolutionResult createItem(String id) {
            ProviderKey key = ProviderKey.minecraft(id);
            Material material = resolveVanillaMaterial(id);
            if (material == null || material == Material.AIR || material.isAir()) {
                return ResolutionResult.unknownId(key, "Unknown or disallowed vanilla material: '" + id + "'");
            }
            return ResolutionResult.resolved(key, itemStackFactory.apply(material));
        }

        @Override
        public Optional<String> identifyItemId(ItemStack stack) {
            if (stack == null || stack.getType() == Material.AIR || stack.getType().isAir()) {
                return Optional.empty();
            }
            return Optional.of(stack.getType().name().toLowerCase(Locale.ROOT));
        }

        @Nullable
        private Material resolveVanillaMaterial(String id) {
            if (id == null || id.isBlank() || id.contains(":")) {
                return null;
            }
            try {
                return Material.valueOf(id.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }

    private final class BuiltInAlliumProviderAdapter implements ItemProviderAdapter {

        @Override
        public String providerName() {
            return ProviderKey.ALLIUM;
        }

        @Override
        public ProviderStatus status() {
            return ProviderStatus.READY;
        }

        @Override
        public ResolutionResult createItem(String id) {
            ProviderKey key = ProviderKey.allium(id);
            AlliumItemDefinition def = alliumDefinitions.get(id.trim().toLowerCase(Locale.ROOT));
            if (def == null) {
                return ResolutionResult.unknownId(key, "Unknown Allium item: '" + key + "'");
            }
            ItemStack stack = itemStackFactory.apply(def.carrierMaterial());
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                if (def.customModelData() != null) {
                    meta.setCustomModelData(def.customModelData());
                }
                if (def.displayName() != null) {
                    String name = def.displayName();
                    if ((name.contains("&") || name.contains("<")) && !name.contains("§")) {
                        name = codes.castled.allium.text.TextFormatter.toLegacy(name);
                    }
                    meta.setDisplayName(name);
                }
                if (!def.lore().isEmpty()) {
                    java.util.List<String> lines = new java.util.ArrayList<>(def.lore().size());
                    for (String line : def.lore()) {
                        if ((line.contains("&") || line.contains("<")) && !line.contains("§")) {
                            lines.add(codes.castled.allium.text.TextFormatter.toLegacy(line));
                        } else {
                            lines.add(line);
                        }
                    }
                    meta.setLore(lines);
                }
                if (!def.enchantments().isEmpty()) {
                    for (Map.Entry<String, Integer> entry : def.enchantments().entrySet()) {
                        try {
                            codes.castled.allium.item.library.EnchantmentAdapter.find(entry.getKey())
                                    .ifPresent(ench -> meta.addEnchant(ench, entry.getValue(), true));
                        } catch (RuntimeException | LinkageError ignored) {
                            // No Bukkit enchantment registry in pure unit-test environments
                        }
                    }
                }
                if (def.unbreakable()) {
                    meta.setUnbreakable(true);
                }
                if (!def.hideFlags().isEmpty()) {
                    for (String rawFlag : def.hideFlags()) {
                        if ("all".equalsIgnoreCase(rawFlag)) {
                            meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
                        } else {
                            try {
                                meta.addItemFlags(org.bukkit.inventory.ItemFlag.valueOf(rawFlag.trim().toUpperCase(Locale.ROOT)));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                }
                stack.setItemMeta(meta);
            }
            return ResolutionResult.resolved(key, stack);
        }

        @Override
        public Optional<String> identifyItemId(ItemStack stack) {
            if (stack == null || stack.getItemMeta() == null || stack.getItemMeta().getPersistentDataContainer() == null) {
                return Optional.empty();
            }
            PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
            String provider = pdc.get(KEY_PROVIDER, PersistentDataType.STRING);
            if (!ProviderKey.ALLIUM.equals(provider)) {
                return Optional.empty();
            }
            return Optional.ofNullable(pdc.get(KEY_ITEM_ID, PersistentDataType.STRING));
        }
    }
}
