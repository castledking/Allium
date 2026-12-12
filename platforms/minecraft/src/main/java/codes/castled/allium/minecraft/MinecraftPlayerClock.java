package codes.castled.allium.minecraft;

import net.minecraft.core.Holder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Optional;

/**
 * A player's own time from 26.1, where each dimension's day runs on a world clock. The NeoForge JAR
 * also runs on 1.21.11, which has no clocks: there the older day-time packet is used, by reflection.
 */
public final class MinecraftPlayerClock implements MinecraftNativePlatform.PlayerClock {
    private static volatile Boolean clocks;

    @Override
    public long dayTime(ServerLevel level) {
        if (hasClocks()) {
            Optional<Holder<WorldClock>> clock = level.dimensionType().defaultClock();
            return clock.isPresent() ? totalTicks(level.clockManager(), clock.get()) : -1L;
        }
        return DayTime.dayTime(level);
    }

    @Override
    public Packet<?> time(ServerLevel level, long dayTime, boolean moving) {
        if (hasClocks()) {
            Optional<Holder<WorldClock>> clock = level.dimensionType().defaultClock();
            if (!clock.isPresent()) return null;
            return new ClientboundSetTimePacket(level.getGameTime(),
                    Collections.singletonMap(clock.get(), new ClockNetworkState(dayTime, 0F, moving ? 1F : 0F)));
        }
        return DayTime.packet(level, dayTime, moving);
    }

    @Override
    public Packet<?> worldTime(ServerLevel level) {
        return hasClocks() ? level.clockManager().createFullSyncPacket() : null;
    }

    private static Method managerTotalTicks;
    private static Method managerInstance;
    private static Method instanceTotalTicks;

    /** A clock's ticks: read from the manager until 26.2, from the clock's instance from 26.3. */
    private static long totalTicks(Object manager, Object clock) {
        try {
            if (managerTotalTicks == null && managerInstance == null) {
                for (Method method : manager.getClass().getMethods()) {
                    if (method.getParameterCount() != 1) continue;
                    if (method.getName().equals("getTotalTicks")) managerTotalTicks = method;
                    else if (method.getName().equals("getInstance")) managerInstance = method;
                }
            }
            if (managerTotalTicks != null) return (Long) managerTotalTicks.invoke(manager, clock);
            if (managerInstance == null) return -1L;
            Object instance = managerInstance.invoke(manager, clock);
            if (instance == null) return -1L;
            if (instanceTotalTicks == null) instanceTotalTicks = instance.getClass().getMethod("totalTicks");
            return (Long) instanceTotalTicks.invoke(instance);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return -1L;
        }
    }

    private static boolean hasClocks() {
        Boolean known = clocks;
        if (known == null) {
            try {
                Class.forName("net.minecraft.world.clock.WorldClock", false, MinecraftPlayerClock.class.getClassLoader());
                known = Boolean.TRUE;
            } catch (ClassNotFoundException | LinkageError absent) {
                known = Boolean.FALSE;
            }
            clocks = known;
        }
        return known;
    }

    /** 1.21.11's day time and packet, reached by reflection since this class is compiled against 26.x. */
    private static final class DayTime {
        private static Method dayTime;
        private static Method gameTime;
        private static Constructor<?> packet;

        static long dayTime(ServerLevel level) {
            try {
                if (dayTime == null) dayTime = level.getClass().getMethod("getDayTime");
                return (Long) dayTime.invoke(level);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return -1L;
            }
        }

        static Packet<?> packet(ServerLevel level, long day, boolean moving) {
            try {
                if (gameTime == null) gameTime = level.getClass().getMethod("getGameTime");
                if (packet == null) packet = ClientboundSetTimePacket.class.getConstructor(long.class, long.class, boolean.class);
                return (Packet<?>) packet.newInstance(gameTime.invoke(level), day, moving);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return null;
            }
        }
    }
}
