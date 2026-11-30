package codes.castled.allium.item.provider.nightcore;

import codes.castled.allium.item.AlliumItemDefinition;
import codes.castled.allium.item.ItemRef;
import codes.castled.allium.item.ItemService;
import codes.castled.allium.item.ProviderKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import su.nightexpress.nightcore.integration.item.ItemBridge;
import su.nightexpress.nightcore.integration.item.adapter.IdentifiableItemAdapter;
import su.nightexpress.nightcore.integration.item.data.ItemIdData;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Registers Allium's built-in and addon items as the {@code allium} item provider in NightCore's
 * {@link ItemBridge}, so plugins like ExcellentShop can buy, sell, and display Allium items
 * ({@code Provider: allium} / {@code Material: allium:<id>}) with full HMAC signature verification.
 */
public final class NightCoreItemBridge {

    public static final String PROVIDER_NAME = "allium";

    private NightCoreItemBridge() {
    }

    /**
     * Registers the {@code allium} adapter with NightCore's {@link ItemBridge} and returns a
     * callback that unregisters it on shutdown.
     */
    public static Runnable register(ItemService items, Consumer<String> info, Consumer<String> warn) {
        Objects.requireNonNull(items, "items");
        AlliumItemAdapter adapter = new AlliumItemAdapter(items);
        ItemBridge.register(adapter);
        if (info != null) {
            info.accept("Registered NightCore ItemBridge provider 'allium' for ExcellentShop and NightCore plugins.");
        }
        return () -> {
            try {
                if (ItemBridge.getAdapter(PROVIDER_NAME) == adapter) {
                    ItemBridge.registry().unregister(PROVIDER_NAME);
                }
            } catch (Throwable failure) {
                if (warn != null) {
                    warn.accept("Could not unregister NightCore ItemBridge provider 'allium': " + failure.getMessage());
                }
            }
        };
    }

    static final class AlliumItemAdapter extends IdentifiableItemAdapter {

        private final ItemService items;

        AlliumItemAdapter(ItemService items) {
            super(PROVIDER_NAME);
            this.items = items;
        }

        @Override
        @Nullable
        public ItemStack createItem(@NotNull String rawId) {
            String localId = normalizeId(rawId);
            if (localId == null) return null;
            ProviderKey key = ProviderKey.allium(localId);
            ItemRef ref = items.refForKey(key);
            return items.create(ref).itemStack().orElse(null);
        }

        @Override
        @Nullable
        public String getItemId(@NotNull ItemStack stack) {
            if (stack.getType().isAir()) return null;
            Optional<ItemRef> identified = items.identify(stack);
            if (identified.isEmpty()) return null;
            ItemRef ref = identified.get();
            if (!ref.appearance().isAllium()) return null;
            String localId = ref.appearance().id();
            Optional<AlliumItemDefinition> definition = items.getAlliumItem(localId);
            if (definition.isPresent()
                    && (definition.get().signed() || definition.get().privileged())
                    && ref.behaviorId().isEmpty()) {
                return null;
            }
            return localId;
        }

        @Override
        public boolean canHandle(@NotNull ItemStack stack) {
            return getItemId(stack) != null;
        }

        @Override
        public boolean canHandle(@NotNull ItemIdData data) {
            String localId = normalizeId(data.getItemId());
            return localId != null && items.getAlliumItem(localId).isPresent();
        }

        @Nullable
        static String normalizeId(@Nullable String rawId) {
            if (rawId == null) return null;
            String trimmed = rawId.trim().toLowerCase(Locale.ROOT);
            if (trimmed.startsWith("allium:")) {
                trimmed = trimmed.substring("allium:".length()).trim();
            }
            return trimmed.isEmpty() ? null : trimmed;
        }
    }
}
