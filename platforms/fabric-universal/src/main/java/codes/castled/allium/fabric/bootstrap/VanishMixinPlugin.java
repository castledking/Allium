package codes.castled.allium.fabric.bootstrap;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * The universal jar carries every Fabric adapter's classes, each remapped (or not) for its own
 * game version, and one narrow mixin config per adapter. This plugin (shared by all three
 * configs) applies a config's mixins only when that config belongs to the adapter for the
 * running game version, mirroring the ranges in {@link FabricBootstrap}; on versions with no
 * mixin adapter (1.14 legacy) nothing applies.
 */
public final class VanishMixinPlugin implements IMixinConfigPlugin {

    private String configPackage = "";
    private String adapterPackage = "";

    @Override
    public void onLoad(String mixinPackage) {
        configPackage = mixinPackage == null ? "" : mixinPackage;
        adapterPackage = adapterMixinPackage();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !adapterPackage.isEmpty() && configPackage.startsWith(adapterPackage);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    private static String adapterMixinPackage() {
        String game;
        try {
            game = FabricLoader.getInstance().getModContainer("minecraft").get().getMetadata()
                    .getVersion().getFriendlyString();
        } catch (RuntimeException | LinkageError unavailable) {
            return "";
        }
        String base = game.split("[-+]")[0];
        String[] parts = base.split("\\.");
        if (parts.length < 2) return "";
        int major;
        int minor;
        int patch = 0;
        try {
            major = Integer.parseInt(parts[0]);
            minor = Integer.parseInt(parts[1]);
            if (parts.length >= 3) patch = Integer.parseInt(parts[2]);
        } catch (NumberFormatException unparsable) {
            return "";
        }
        if (major >= 26) return "codes.castled.allium.minecraft.mixin";
        if (major == 1 && minor == 21 && patch >= 11) return "codes.castled.allium.fabric.v12111.mixin";
        if (major == 1 && minor >= 19) return "codes.castled.allium.fabric.v1201.mixin";
        return "";
    }
}
