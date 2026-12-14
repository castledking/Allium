package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeFireworks.Explosion;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Firework rockets from 1.20.5: the {@code minecraft:fireworks} data component. */
public final class MinecraftFireworks implements MinecraftNativePlatform.Fireworks {
    public static final MinecraftFireworks INSTANCE = new MinecraftFireworks();

    private MinecraftFireworks() {}

    @Override
    public int explosions(ItemStack rocket) {
        return current(rocket).explosions().size();
    }

    @Override
    public int power(ItemStack rocket) {
        return current(rocket).flightDuration();
    }

    @Override
    public void edit(ItemStack rocket, boolean clear, Integer power, List<Explosion> add) {
        Fireworks current = current(rocket);
        List<FireworkExplosion> explosions = clear ? new ArrayList<FireworkExplosion>() : new ArrayList<FireworkExplosion>(current.explosions());
        for (Explosion explosion : add) {
            explosions.add(new FireworkExplosion(FireworkExplosion.Shape.valueOf(explosion.shape.toUpperCase(Locale.ROOT)),
                    IntArrayList.wrap(explosion.colors.clone()), IntArrayList.wrap(explosion.fades.clone()), explosion.trail, explosion.twinkle));
        }
        rocket.set(DataComponents.FIREWORKS, new Fireworks(power == null ? current.flightDuration() : power, explosions));
    }

    private static Fireworks current(ItemStack rocket) {
        Fireworks current = rocket.get(DataComponents.FIREWORKS);
        return current == null ? new Fireworks(1, new ArrayList<FireworkExplosion>()) : current;
    }
}
