package codes.castled.crops;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPickItemFromEntity;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/**
 * Pick block on a planted crop selects its seeds. Since 1.21.4 the server resolves pick block, and
 * an interaction entity has no pick result, so Paper fires no event: the packet is read here.
 * Only created with PacketEvents.
 */
final class CropPicker extends PacketListenerAbstract implements AutoCloseable {
    /** The server's entity pick reach beyond the player's interaction range. */
    private static final double SLACK = 3;

    private final CropsPlugin plugin;
    private final ModelWorld world;
    private final Planting crops;

    CropPicker(CropsPlugin plugin, ModelWorld world, Planting crops) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = plugin;
        this.world = world;
        this.crops = crops;
        PacketEvents.getAPI().getEventManager().registerListener(this);
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Client.PICK_ITEM_FROM_ENTITY
                || !(event.getPlayer() instanceof Player player)) return;
        var placed = world.byEntityId(new WrapperPlayClientPickItemFromEntity(event).getEntityId());
        if (placed == null || !placed.kind.equals("crop")) return;
        plugin.connection().runForEntity(player, () -> pick(player, placed), null, 0L);
    }

    private void pick(Player player, ModelWorld.Placed placed) {
        if (!player.isOnline() || !placed.active || !placed.hitbox.isValid()
                || !placed.hitbox.getWorld().equals(player.getWorld())) return;
        double reach = interactionRange(player) + SLACK;
        if (player.getEyeLocation().distanceSquared(placed.hitbox.getLocation()) > reach * reach) return;
        var crop = crops.crop(placed.type);
        if (crop == null || crop.seed() == null || crop.seed().isBlank()) return;
        String seed = crop.seed();
        PickSlots.pick(player.getInventory(), player.getGameMode() == GameMode.CREATIVE,
                stack -> seed.equals(plugin.reference(stack)), () -> plugin.item(seed, 1));
    }

    private static double interactionRange(Player player) {
        try {
            var attribute = org.bukkit.Registry.ATTRIBUTE.get(org.bukkit.NamespacedKey.minecraft("entity_interaction_range"));
            var instance = attribute == null ? null : player.getAttribute(attribute);
            if (instance != null) return instance.getValue();
        } catch (RuntimeException | LinkageError older) {
            // Servers before the reach attributes: vanilla's fixed reach.
        }
        return player.getGameMode() == GameMode.CREATIVE ? 5 : 3;
    }

    @Override
    public void close() {
        try {
            PacketEvents.getAPI().getEventManager().unregisterListener(this);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }
}
