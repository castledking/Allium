package codes.castled.spawnercraft;

import codes.castled.allium.api.AddonItems;
import codes.castled.allium.api.ItemDefinition;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

final class Heads {
    private static final String HEAD_BEHAVIOR = "spawnercraft:sc_";
    private static final String TEXTURE_HOST = "textures.minecraft.net";
    private static final String TEXTURE_PATH = "/texture/";
    private static final Map<String, String> DEFAULT_HEADS = Map.of(
            "sheep", "white_sheep_head", "wolf", "ashen_wolf_head", "rabbit", "brown_rabbit_head");
    private static final Set<NamespacedKey> SIGNED_TAGS = Set.of(
            new NamespacedKey("allium", "behavior_id"), new NamespacedKey("allium", "signature"),
            new NamespacedKey("allium", "instance_uuid"));
    // Older head drops found on SF with the corresponding catalogue mob sound.
    private static final Map<String, String> OLD_TEXTURES = Map.of(
            "51a57c3d0a9b10e13f66df74200cb8a6d484c672226812d74e25f6c027410616", "toast_rabbit_head",
            "233326765a190ebf90d5486d71f20e2597e4bee2a391fecbbd80debfe1f82d78", "jeb_sheep_head",
            "9b1760e3778f8087046b86bec6a0a83a567625f30f0d6bce866d4bed95dba6c1", "temperate_pig_head",
            "8f8ce3915a21168d8394214552e855e9e382001d596972fe3c009ea7d", "cow_head");

    record Head(String mob, String id, String name, String texture, String sound, double chance,
                double looting, double bonus, String variant) {}

    private final AddonItems items;
    private final Map<String, Head> byId = new LinkedHashMap<>();
    private final Map<String, Head> byTexture = new HashMap<>();
    private final Map<String, List<Head>> byMob = new TreeMap<>();
    private final Set<String> ingredientMobs;
    private final Map<String, EntityType> types = new TreeMap<>();
    private final Map<String, ItemStack> prototypes = new java.util.concurrent.ConcurrentHashMap<>();

    Heads(AddonItems items, InputStream catalog, InputStream legacy, Collection<String> ingredients) throws IOException {
        this.items = items;
        this.ingredientMobs = Set.copyOf(ingredients);
        for (EntityType type : EntityType.values()) {
            if (type != EntityType.UNKNOWN && type.isAlive() && type.isSpawnable() && isIngredient(type.getKey().getKey())) {
                types.put(type.getKey().getKey(), type);
            }
        }
        load(catalog);
        load(legacy);
        for (String mob : ingredientMobs) {
            if (!byMob.containsKey(mob)) throw new IllegalArgumentException("Unknown ingredient-mobs entry: " + mob);
        }
        OLD_TEXTURES.forEach((texture, id) -> {
            Head head = byId.get(id);
            if (head != null) byTexture.putIfAbsent(texture, head);
        });
        Material core = Optional.ofNullable(Material.matchMaterial("TRIAL_SPAWNER")).orElse(Material.SPAWNER);
        items.defineStackableSigned(new ItemDefinition("spawner_core", core, "Spawner Core", null, Map.of(), true));
        items.defineVariants("spawner_core", types.keySet(), this::initializeCore);
    }

    private void load(InputStream catalog) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(catalog, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t", -1);
                var head = new Head(f[0], f[1], f[2], f[3], f[4], Double.parseDouble(f[5]),
                        Double.parseDouble(f[6]), Double.parseDouble(f[7]), f.length > 8 ? f[8] : "");
                if (byId.putIfAbsent(head.id(), head) != null) throw new IOException("Duplicate head ID " + head.id());
                byMob.computeIfAbsent(head.mob(), ignored -> new ArrayList<>()).add(head);
                if (carrier(head) == Material.PLAYER_HEAD) byTexture.putIfAbsent(head.texture(), head);
                items.defineStackableSigned(new ItemDefinition(itemId(head), carrier(head), head.name(), null, Map.of(), true));
                items.decorate(itemId(head), stack -> decorateHead(stack, head));
            }
        }
    }

    private static Material carrier(Head head) {
        if (head.texture().length() > 48) return Material.PLAYER_HEAD;
        Material material = Material.getMaterial(head.texture());
        return material == null ? Material.PLAYER_HEAD : material;
    }

    private static String itemId(Head head) {
        return "sc_" + head.id();
    }

    Collection<String> ids() { return byId.keySet(); }
    Collection<String> mobs() { return byMob.keySet(); }
    Set<String> ingredientMobs() { return ingredientMobs; }
    boolean isIngredient(String mob) { return mob != null && ingredientMobs.contains(mob); }
    EntityType type(String mob) { return types.get(mob); }

    Head find(String idOrMob) {
        Head head = byId.get(idOrMob);
        if (head != null) return head;
        Head preferred = byId.get(DEFAULT_HEADS.getOrDefault(idOrMob, idOrMob + "_head"));
        return preferred != null ? preferred : byMob.getOrDefault(idOrMob, List.of()).stream().findFirst().orElse(null);
    }

    String mob(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0 || !stack.hasItemMeta() || !(stack.getItemMeta() instanceof SkullMeta skull)) return null;
        String behavior = items.identify(stack).flatMap(ref -> ref.behavior()).orElse(null);
        if (behavior != null) {
            if (!behavior.startsWith(HEAD_BEHAVIOR)) return null;
            Head head = byId.get(behavior.substring(HEAD_BEHAVIOR.length()));
            return head != null && carrier(head) == stack.getType() ? head.mob() : null;
        }
        if (stack.getType() != Material.PLAYER_HEAD
                || !Collections.disjoint(skull.getPersistentDataContainer().getKeys(), SIGNED_TAGS)) return null;
        return legacyMob(skull);
    }

    private Head skin(PlayerProfile profile) {
        if (profile == null) return null;
        URL skin = profile.getTextures().getSkin();
        if (skin == null || !TEXTURE_HOST.equalsIgnoreCase(skin.getHost()) || !skin.getPath().startsWith(TEXTURE_PATH)) return null;
        return byTexture.get(skin.getPath().substring(TEXTURE_PATH.length()));
    }

    // Inspect only generated loot. Never remove signed items, other plugins' tagged heads
    // or ordinary vanilla skulls. Older packs can omit the note sound.
    boolean isDatapackDrop(ItemStack stack, String mob) {
        if (stack == null || stack.getType() != Material.PLAYER_HEAD || !(stack.getItemMeta() instanceof SkullMeta skull)
                || !skull.getPersistentDataContainer().getKeys().isEmpty()) return false;
        Head head = skin(skull.getOwnerProfile());
        if (head == null || !head.mob().equals(mob)) return false;
        NamespacedKey sound = noteSound(skull);
        return sound == null || head.sound().equals(sound.toString());
    }

    private String legacyMob(SkullMeta skull) {
        var profile = skull.getOwnerProfile();
        Head head = skin(profile);
        if (head == null) return null;
        NamespacedKey sound = noteSound(skull);
        if (sound != null && head.sound().equals(sound.toString())) return head.mob();

        // Allium also used a deterministic profile ID on servers without a note sound API.
        UUID legacyId = UUID.nameUUIDFromBytes(("allium:mobhead:" + head.mob().toUpperCase(Locale.ROOT))
                .getBytes(StandardCharsets.UTF_8));
        return legacyId.equals(profile.getUniqueId()) ? head.mob() : null;
    }

    private static NamespacedKey noteSound(SkullMeta skull) {
        try {
            return skull.getNoteBlockSound();
        } catch (LinkageError unavailable) {
            return null;
        }
    }

    String coreMob(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0 || (stack.getType() != Material.SPAWNER && !stack.getType().name().equals("TRIAL_SPAWNER"))
                || !stack.hasItemMeta()) return null;
        return items.identify(stack).filter(ref -> ref.behavior().filter("spawnercraft:spawner_core"::equals).isPresent())
                .map(ref -> ref.state().getOrDefault("mob", "")).orElse(null);
    }

    ItemStack create(Head head) {
        return prototypes.computeIfAbsent(head.id(), ignored ->
                items.create("allium:" + itemId(head), 1).stack().orElseThrow()).clone();
    }

    private void decorateHead(ItemStack stack, Head head) {
        if (!(stack.getItemMeta() instanceof SkullMeta skull)) return;
        if (carrier(head) == Material.PLAYER_HEAD) {
            var profile = Bukkit.createPlayerProfile(UUID.nameUUIDFromBytes(head.texture().getBytes(StandardCharsets.UTF_8)));
            var textures = profile.getTextures();
            try {
                textures.setSkin(URI.create("https://" + TEXTURE_HOST + TEXTURE_PATH + head.texture()).toURL());
            } catch (java.net.MalformedURLException e) {
                throw new IllegalArgumentException("Invalid texture for " + head.id(), e);
            }
            profile.setTextures(textures);
            skull.setOwnerProfile(profile);
            if (!head.sound().isEmpty()) setNoteSound(skull, NamespacedKey.fromString(head.sound()));
        }
        setHeadName(skull, head.name());
        if (isIngredient(head.mob())) {
            skull.setLore(List.of("§7SpawnerCraft ingredient", "§7Right-click to view recipes"));
        }
        stack.setItemMeta(skull);
    }

    /** A custom name inherits italics from the tooltip unless its component explicitly opts out. */
    static void setHeadName(SkullMeta skull, String name) {
        var text = new TextComponent(name);
        text.setItalic(false);
        try {
            // Paper exposes a component setter on the public ItemMeta API.
            SkullMeta.class.getMethod("setDisplayNameComponent", BaseComponent[].class)
                    .invoke(skull, (Object) new BaseComponent[]{text});
            return;
        } catch (NoSuchMethodException spigot) {
            // Spigot's CraftMetaSkull inherits the JSON display name from CraftMetaItem.
            for (Class<?> type = skull.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    var field = type.getDeclaredField("displayName");
                    if (field.getType() != String.class || !field.trySetAccessible()) break;
                    field.set(skull, ComponentSerializer.toString(text));
                    return;
                } catch (NoSuchFieldException inherited) {
                    // Continue up the metadata hierarchy.
                } catch (IllegalAccessException | RuntimeException | LinkageError unsupported) {
                    break;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            // Preserve the catalogue name on unknown metadata implementations.
        }
        skull.setDisplayName(name);
    }

    private static void setNoteSound(SkullMeta skull, NamespacedKey sound) {
        try {
            SkullMeta.class.getMethod("setNoteBlockSound", NamespacedKey.class).invoke(skull, sound);
        } catch (ReflectiveOperationException ignored) {
            // Optional on older server versions.
        }
    }

    ItemStack core(String mob) {
        ItemStack stack = items.create("allium:spawner_core", 1).stack().orElseThrow();
        initializeCore(stack, mob);
        return stack;
    }

    private void initializeCore(ItemStack stack, String mob) {
        if (!items.updateState(stack, Map.of("mob", mob))) throw new IllegalStateException("Could not sign spawner core");
        var meta = stack.getItemMeta();
        meta.setDisplayName("§6" + title(mob) + " Spawner Core");
        meta.setLore(List.of("§7Surround with eight heads of the same mob.", "§7Right-click to view the recipe."));
        stack.setItemMeta(meta);
    }

    List<ItemStack> roll(LivingEntity mob, Player killer, ConfigurationSection config) {
        if (killer == null || !config.getBoolean("drops.enabled", true)) return List.of();
        String mobId = mob.getType().getKey().getKey();
        var candidates = byMob.get(mobId);
        if (candidates == null || !config.getBoolean("drops.mobs." + mobId + ".enabled", true)) return List.of();
        Enchantment enchantment = Enchantment.getByKey(NamespacedKey.minecraft("looting"));
        int looting = enchantment == null ? 0 : killer.getInventory().getItemInMainHand().getEnchantmentLevel(enchantment);
        List<ItemStack> loot = new ArrayList<>(2);
        addRoll(loot, choose(mob, candidates), looting, config);
        if (mobId.equals("wither")) {
            String bonusId = ThreadLocalRandom.current().nextBoolean() ? "wither_projectile_head" : "blue_wither_projectile_head";
            addRoll(loot, byId.get(bonusId), looting, config);
        }
        return loot;
    }

    private void addRoll(List<ItemStack> loot, Head head, int looting, ConfigurationSection config) {
        if (head == null || !config.getBoolean("drops.heads." + head.id() + ".enabled", true)) return;
        double chance = looting == 0 ? setting(config, head, "chance", head.chance())
                : setting(config, head, "looting-chance", head.looting())
                + (looting - 1) * setting(config, head, "looting-per-level", head.bonus());
        if (ThreadLocalRandom.current().nextDouble() < chance) loot.add(create(head));
    }

    private static double setting(ConfigurationSection config, Head head, String field, double fallback) {
        double value = config.getDouble("drops.heads." + head.id() + "." + field,
                config.getDouble("drops.mobs." + head.mob() + "." + field, fallback));
        return Double.isFinite(value) ? Math.max(0, Math.min(1, value)) : fallback;
    }

    private static Head choose(LivingEntity mob, List<Head> candidates) {
        if (mob instanceof Creeper creeper) return findId(candidates, creeper.isPowered() ? "charged_creeper_head" : "creeper_head");
        if (candidates.size() == 1) return candidates.get(0);
        String mobId = mob.getType().getKey().getKey();
        if (mobId.equals("vex")) return candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        if (mobId.equals("wither")) return findId(candidates, "wither_head");
        if (mobId.equals("zombie_nautilus")) return match(candidates, newVariant(mob, "temperate", "getVariant"));
        if (mobId.equals("copper_golem")) {
            String oxidation = newVariant(mob, "unaffected", "getWeatheringState");
            return findId(candidates, oxidation.equals("unaffected") ? "copper_golem_head" : oxidation + "_copper_golem_head");
        }
        if (mob instanceof Sheep sheep) {
            if ("jeb_".equals(sheep.getCustomName())) return findId(candidates, "jeb_sheep_head");
            return match(candidates, lower(sheep.getColor()));
        }
        if (mob instanceof Rabbit rabbit && "Toast".equals(rabbit.getCustomName())) return findId(candidates, "toast_rabbit_head");
        if (mob instanceof Bee bee) {
            String id = (bee.getAnger() > 0 ? "angry_" : "") + (bee.hasNectar() ? "pollinated_" : "") + "bee_head";
            return findId(candidates, id);
        }
        if (mob instanceof Goat goat) return findId(candidates, goat.isScreaming() ? "screaming_goat_head" : "goat_head");
        if (mob instanceof Villager villager) return profession(candidates, platformVariant(Villager.class, villager, "none", "getProfession"));
        if (mob instanceof ZombieVillager villager) return profession(candidates, platformVariant(ZombieVillager.class, villager, "none", "getVillagerProfession"));
        if (mob instanceof Panda panda) {
            String gene = lower(panda.getMainGene());
            String id = switch (gene) {
                case "normal" -> "panda_head";
                case "brown", "weak" -> panda.getMainGene() == panda.getHiddenGene() ? gene + "_panda_head" : "panda_head";
                default -> gene + "_panda_head";
            };
            return findId(candidates, id);
        }
        if (mob instanceof Wolf wolf) {
            String variant = platformVariant(Wolf.class, wolf, "pale");
            return findId(candidates, (wolf.isAngry() ? "angry_" : "") + variant + "_wolf_head");
        }
        if (mob instanceof TraderLlama llama) return findId(candidates, lower(llama.getColor()) + "_trader_llama_head");
        String variant = variant(mob);
        if (variant != null) {
            Head head = match(candidates, variant);
            if (head != null) return head;
            for (Head candidate : candidates) {
                if (candidate.id().startsWith(variant + "_")) return candidate;
            }
        }
        return candidates.get(0);
    }

    private static String variant(LivingEntity mob) {
        if (mob instanceof Axolotl animal) return lower(animal.getVariant());
        if (mob instanceof Cat animal) return platformVariant(Cat.class, animal, "tabby", "getCatType");
        if (mob instanceof Fox animal) return lower(animal.getFoxType());
        if (mob instanceof Frog animal) return platformVariant(Frog.class, animal, "temperate");
        if (mob instanceof Horse animal) return lower(animal.getColor());
        if (mob instanceof Llama animal) return lower(animal.getColor());
        if (mob instanceof MushroomCow animal) return lower(animal.getVariant());
        if (mob instanceof Parrot animal) return switch (animal.getVariant().name()) {
            case "RED" -> "red_blue";
            case "CYAN" -> "yellow_blue";
            default -> lower(animal.getVariant());
        };
        if (mob instanceof Rabbit animal) return switch (animal.getRabbitType()) {
            case BLACK_AND_WHITE -> "white_splotched";
            case SALT_AND_PEPPER -> "salt";
            case THE_KILLER_BUNNY -> "evil";
            default -> lower(animal.getRabbitType());
        };
        if (mob instanceof Chicken animal) return platformVariant(Chicken.class, animal, "temperate");
        if (mob instanceof Cow animal) return platformVariant(Cow.class, animal, "temperate");
        if (mob instanceof Pig animal) return platformVariant(Pig.class, animal, "temperate");
        return null;
    }

    private static String newVariant(LivingEntity mob, String fallback, String method) {
        Class<?> api = mob.getType().getEntityClass();
        return api == null ? fallback : platformVariant(api, mob, fallback, method);
    }

    private static String platformVariant(Class<?> api, LivingEntity mob, String fallback) {
        return platformVariant(api, mob, fallback, "getVariant");
    }

    private static String platformVariant(Class<?> api, LivingEntity mob, String fallback, String method) {
        try {
            Object variant = api.getMethod(method).invoke(mob);
            if (variant instanceof org.bukkit.Keyed keyed) return keyed.getKey().getKey();
            if (variant instanceof Enum<?> value) return lower(value);
        } catch (ReflectiveOperationException ignored) {
            // Older API versions do not expose these variants.
        }
        return fallback;
    }

    private static Head profession(List<Head> heads, String profession) {
        return heads.stream().filter(head -> head.variant().contains("minecraft:" + profession + "\"")).findFirst().orElse(null);
    }

    private static Head match(List<Head> candidates, String variant) {
        return candidates.stream().filter(head -> head.variant().equals(variant)).findFirst().orElse(null);
    }

    private static Head findId(List<Head> candidates, String id) {
        return candidates.stream().filter(head -> head.id().equals(id)).findFirst().orElse(null);
    }

    private static String lower(Enum<?> value) { return value.name().toLowerCase(Locale.ROOT); }

    static String title(String mob) {
        return Arrays.stream(mob.split("_")).filter(s -> !s.isBlank())
                .map(s -> Character.toUpperCase(s.charAt(0)) + s.substring(1)).collect(java.util.stream.Collectors.joining(" "));
    }
}
