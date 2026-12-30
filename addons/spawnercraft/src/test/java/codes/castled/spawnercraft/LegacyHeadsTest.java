package codes.castled.spawnercraft;

import codes.castled.allium.api.AddonItems;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyHeadsTest {
    private static final String COW = "63d621100fea5883922e78bb448056448c983e3f97841948a2da747d6b08b8ab";
    private static final String CREEPER = "f4254838c33ea227ffca223dddaabfe0b0215f70da649e944477f44370ca6952";
    private static final String DROWNED = "c3f7ccf61dbc3f9fe9a6333cde0c0e14399eb2eea71d34cf223b3ace22051";
    private static final UUID CREEPER_PROFILE = UUID.fromString("3629ff31-46fc-3ef0-9e6e-48990fc6c48e");

    private Heads heads;

    @BeforeEach
    void loadCatalog() throws Exception {
        var items = mock(AddonItems.class);
        when(items.identify(any())).thenReturn(Optional.empty());
        heads = new Heads(items, getClass().getResourceAsStream("/heads.tsv"),
                getClass().getResourceAsStream("/legacy-heads.tsv"), List.of("cow", "creeper"));
    }

    @Test
    void recipesRecognizeStoredAlliumAndDatapackHeads() throws Exception {
        assertEquals("cow", heads.mob(head(COW, null, "entity.cow.ambient", Set.of())));
        assertEquals("creeper", heads.mob(head(CREEPER, CREEPER_PROFILE, null, Set.of())));
        assertEquals("drowned", heads.mob(head(DROWNED, new UUID(0, 0), "entity.drowned.ambient", Set.of())));
        assertFalse(heads.isIngredient("drowned"));
    }

    @Test
    void packFilteringMatchesTheDeadMobAndPreservesSignedItemsAndVanillaSkulls() throws Exception {
        var cow = head(COW, null, "entity.cow.ambient", Set.of());
        assertTrue(heads.isDatapackDrop(cow, "cow"));
        assertFalse(heads.isDatapackDrop(cow, "sheep"));
        assertFalse(heads.isDatapackDrop(head(COW, null, "entity.cow.ambient",
                Set.of(new NamespacedKey("allium", "signature"))), "cow"));
        assertFalse(heads.isDatapackDrop(head(COW, null, "entity.pig.ambient", Set.of()), "cow"));
        assertFalse(heads.isDatapackDrop(new ItemStack(Material.SKELETON_SKULL), "skeleton"));
        assertTrue(heads.isDatapackDrop(head("233326765a190ebf90d5486d71f20e2597e4bee2a391fecbbd80debfe1f82d78",
                null, "entity.sheep.shear", Set.of()), "sheep"));
    }

    @Test
    void rejectsUnmarkedAndMismatchedSkinsAndUnverifiedSignedHeads() throws Exception {
        assertNull(heads.mob(head(DROWNED, null, null, Set.of())));
        assertNull(heads.mob(head(DROWNED, null, "entity.creeper.hurt", Set.of())));
        assertNull(heads.mob(head("a".repeat(64), null, "entity.drowned.ambient", Set.of())));
        assertNull(heads.mob(head(DROWNED, null, "entity.drowned.ambient",
                Set.of(new NamespacedKey("allium", "behavior_id")))));
    }

    @Test
    void genericHeadsUseLegacySkinsAndExplicitVariantsAreStillAvailable() {
        assertEquals(COW, heads.find("cow").texture());
        assertEquals("white_sheep_head", heads.find("sheep").id());
        assertEquals("ashen_wolf_head", heads.find("wolf").id());
        assertEquals("pale_wolf_head", heads.find("pale_wolf_head").id());
        assertEquals("warm_cow_head", heads.find("warm_cow_head").id());
    }

    private static ItemStack head(String texture, UUID uuid, String sound, Set<NamespacedKey> tags) throws Exception {
        var stack = mock(ItemStack.class);
        var meta = mock(SkullMeta.class);
        var pdc = mock(PersistentDataContainer.class);
        var profile = mock(PlayerProfile.class);
        var textures = mock(PlayerTextures.class);
        when(stack.getType()).thenReturn(Material.PLAYER_HEAD);
        when(stack.getAmount()).thenReturn(8);
        when(stack.hasItemMeta()).thenReturn(true);
        when(stack.getItemMeta()).thenReturn(meta);
        when(meta.getPersistentDataContainer()).thenReturn(pdc);
        when(pdc.getKeys()).thenReturn(tags);
        when(meta.getOwnerProfile()).thenReturn(profile);
        when(profile.getUniqueId()).thenReturn(uuid);
        when(profile.getTextures()).thenReturn(textures);
        when(textures.getSkin()).thenReturn(URI.create("http://textures.minecraft.net/texture/" + texture).toURL());
        if (sound != null) when(meta.getNoteBlockSound()).thenReturn(NamespacedKey.minecraft(sound));
        return stack;
    }
}
