package codes.castled.spawnercraft;

import codes.castled.allium.api.AddonItems;
import codes.castled.allium.api.ItemIdentity;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IngredientHeadsTest {
    private static final Set<String> SHOP = Set.of("chicken", "pig", "sheep", "cow", "zombie",
            "skeleton", "spider", "creeper", "squid", "glow_squid", "slime", "magma_cube",
            "blaze", "iron_golem", "enderman");
    private final AddonItems items = mock(AddonItems.class);
    private final Map<String, Consumer<ItemStack>> decorators = new HashMap<>();
    private Heads heads;
    private YamlConfiguration defaults;

    @BeforeEach
    void setup() throws Exception {
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            defaults = YamlConfiguration.loadConfiguration(reader);
        }
        // An existing SF config has no ingredient-mobs key. Bukkit loads bundled defaults beneath it.
        var config = new YamlConfiguration();
        config.setDefaults(defaults);
        doAnswer(call -> {
            decorators.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(items).decorate(anyString(), any());
        heads = new Heads(items, getClass().getResourceAsStream("/heads.tsv"),
                getClass().getResourceAsStream("/legacy-heads.tsv"), config.getStringList("ingredient-mobs"));
    }

    private ItemStack signedHead(String id) {
        var stack = mock(ItemStack.class);
        var skull = mock(SkullMeta.class);
        when(stack.getAmount()).thenReturn(1);
        when(stack.getType()).thenReturn(Material.PLAYER_HEAD);
        when(stack.hasItemMeta()).thenReturn(true);
        when(stack.getItemMeta()).thenReturn(skull);
        when(items.identify(stack)).thenReturn(Optional.of(new ItemIdentity("allium:sc_" + id,
                Optional.of("spawnercraft:sc_" + id), Map.of())));
        return stack;
    }

    @Test
    void onlyShopFamiliesRegisterCoresAndMatchAnyRecipeIncludingImports() {
        verify(items).defineVariants(eq("spawner_core"), eq(SHOP), any());
        assertEquals(SHOP, heads.ingredientMobs());
        assertTrue(heads.mobs().contains("fox"));
        var cards = mock(HeadRecipes.Cards.class);
        when(cards.supports(anyString())).thenReturn(true);
        var recipes = new HeadRecipes(heads, items, () -> cards);
        var imported = new YamlConfiguration();
        PlushieImport.merge(imported, List.of("fox"), Set.of("fox_plushie"));
        recipes.load(defaults.getConfigurationSection("recipes"), imported.getConfigurationSection("recipes"));
        for (String mob : heads.mobs()) {
            assertEquals(SHOP.contains(mob) ? 1 : 0, recipes.forMob(mob, true).size(), mob);
            assertEquals(SHOP.contains(mob) ? 2 : 0, recipes.forMob(mob, false).size(), mob);
        }
        var paper = mock(ItemStack.class);
        when(paper.getAmount()).thenReturn(1);
        when(paper.getType()).thenReturn(Material.PAPER);
        var grid = new ItemStack[9];
        Arrays.fill(grid, signedHead("fox_head"));
        grid[4] = paper;
        assertEquals("fox", heads.mob(grid[0]));
        assertNull(recipes.match(grid));
        Arrays.fill(grid, signedHead("warm_cow_head"));
        grid[4] = paper;
        assertEquals("cow", recipes.match(grid).mob());
    }

    @Test
    void decorativeHeadsKeepVanillaClicksAndPlacementWhileIngredientsOpenGuideAndBlockOffHandPlacement() {
        var player = mock(Player.class);
        when(player.hasPermission("spawnercraft.use")).thenReturn(true);
        var guide = mock(HeadInteractions.GuideOpener.class);
        var listener = new HeadInteractions(heads, guide);
        var click = mock(PlayerInteractEvent.class);
        var place = mock(BlockPlaceEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getHand()).thenReturn(EquipmentSlot.HAND);
        when(place.getHand()).thenReturn(EquipmentSlot.OFF_HAND);
        var fox = signedHead("fox_head");
        var cow = signedHead("warm_cow_head");
        when(click.getItem()).thenReturn(fox);
        when(place.getItemInHand()).thenReturn(fox);
        listener.onInteract(click);
        listener.onIngredientPlace(place);
        verifyNoInteractions(guide);
        verify(click, never()).setCancelled(anyBoolean());
        verify(place, never()).setCancelled(anyBoolean());
        when(click.getItem()).thenReturn(cow);
        when(place.getItemInHand()).thenReturn(cow);
        listener.onInteract(click);
        listener.onIngredientPlace(place);
        verify(guide).open(player, "cow", false);
        verify(click).setCancelled(true);
        verify(place).setCancelled(true);
    }

    @Test
    void headPresentationOnlyAdvertisesARecipeToIngredientFamilies() {
        var profile = mock(PlayerProfile.class);
        when(profile.getTextures()).thenReturn(mock(PlayerTextures.class));
        var fox = signedHead("fox_head");
        var cow = signedHead("warm_cow_head");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.createPlayerProfile(any(UUID.class))).thenReturn(profile);
            decorators.get("sc_fox_head").accept(fox);
            decorators.get("sc_warm_cow_head").accept(cow);
        }
        verify(fox.getItemMeta(), never()).setLore(any());
        verify(fox.getItemMeta()).setDisplayName("Fox Head");
        verify(cow.getItemMeta()).setLore(List.of("§7SpawnerCraft ingredient", "§7Right-click to view recipes"));
    }
}
