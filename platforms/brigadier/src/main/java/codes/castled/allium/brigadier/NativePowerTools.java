package codes.castled.allium.brigadier;

import codes.castled.allium.brigadier.NativePowerToolStore.Tool;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.tool.powertool.*;

import java.util.*;
import java.util.function.LongSupplier;

/** Server-thread interaction handler. Only signed server-authored actions reach the command dispatcher. */
final class NativePowerTools<S, P> implements NativePlatform.PowerTools<S, P> {
    private final NativePlatform<S, P> platform;
    private final NativePowerToolStore store;
    private final NativeCommandPolicy policy;
    private final LongSupplier clock;
    private final PowerToolCooldownTracker cooldowns;
    private final Set<UUID> disabled = new HashSet<>();
    private final Set<UUID> running = new HashSet<>();
    private record Delayed(long due, long order, UUID player, Runnable run) {}
    private final Queue<Delayed> queue = new PriorityQueue<>(Comparator.comparingLong(Delayed::due).thenComparingLong(Delayed::order));
    private long tick, order;

    NativePowerTools(NativePlatform<S, P> platform, NativePowerToolStore store, NativeCommandPolicy policy, LongSupplier clock) {
        this.platform = platform;
        this.store = store;
        this.policy = policy;
        this.clock = clock;
        this.cooldowns = new PowerToolCooldownTracker(clock);
    }

    boolean toggle(UUID id) {
        if (disabled.remove(id)) return true;
        disabled.add(id);
        return false;
    }

    boolean enabled(S source) {
        var config = platform.config(source);
        return (policy == null || !policy.disabled("powertool")) && config.isModuleEnabled("tools")
                && config.raw().getBoolean("powertools.enabled", true);
    }

    static boolean allowedConsole(NativeConfig config, String command) {
        var raw = config.raw();
        return !command.contains("\n") && !command.contains("\r")
                && PowerToolSecurity.isConsoleCommandAllowed(command, raw.getStringList("powertools.console-allowlist"))
                && !(raw.getBoolean("powertools.block-selectors", true) && PowerToolSecurity.containsSelectors(command));
    }

    @Override public void quit(UUID id) {
        queue.removeIf(task -> task.player().equals(id));
        cooldowns.clearPlayer(id);
        disabled.remove(id);
    }

    @Override public void tick() {
        tick++;
        if (tick % 1200 == 0) cooldowns.cleanupExpired();
        while (!queue.isEmpty() && queue.peek().due() <= tick) queue.remove().run().run();
    }

    private boolean allowed(P player, String node) {
        return node == null || NativePermissions.has(platform.id(player), node, platform.isGamemasterPlayer(player));
    }

    private boolean mayUse(P player, Tool tool, PowerToolBinding binding) {
        return NativePermissions.has(platform.id(player), "allium.powertool.use", true)
                && allowed(player, tool.actions().usePermission()) && allowed(player, binding.requirePermission());
    }

    @Override
    public boolean interact(S source, P player, NativePlatform.ToolStack stack, String event, boolean offhand,
                            boolean sneaking, String target, UUID targetId) {
        UUID id = platform.id(player);
        if (!enabled(source) || disabled.contains(id) || !running.add(id)) return false;
        try {
            Tool tool = store.read(stack);
            if (tool == null) return false;
            var params = tool.actions().parameters();
            PowerToolTrigger shifted = sneaking ? PowerToolTrigger.parse("shift-" + event) : null;
            PowerToolBinding binding = shifted == null ? null : params.binding(shifted);
            if (binding == null) binding = params.binding(PowerToolTrigger.parse(event));
            String hand = offhand ? "off" : "main";
            if (binding == null || !binding.matchesHand(hand) || !binding.matchesSneak(sneaking)) return false;
            var pos = platform.positionOf(player);
            if (!binding.matchesWorld(pos.world)) return false;
            if (!mayUse(player, tool, binding)) {
                NativeMessages.say(platform, source, "error.no-permission", "{prefix} &cYou cannot use this tool.", "{cmd}", "powertool");
                return binding.cancelInteraction();
            }
            if (!cooldowns.tryAcquireClickGuard(id, binding.trigger(), params.clickGuardMillis())) return binding.cancelInteraction();
            var values = new HashMap<String, String>();
            values.put("player", platform.name(player));
            values.put("uuid", id.toString());
            values.put("item", stack.itemId());
            values.put("hand", hand);
            values.put("world", pos.world);
            values.put("x", Integer.toString((int) Math.floor(pos.x)));
            values.put("y", Integer.toString((int) Math.floor(pos.y)));
            values.put("z", Integer.toString((int) Math.floor(pos.z)));
            values.put("yaw", Float.toString(pos.yaw));
            values.put("pitch", Float.toString(pos.pitch));
            if (target != null) values.put("target", target);
            if (targetId != null) values.put("target_uuid", targetId.toString());
            fire(source, player, stack, tool, binding, values);
            return binding.cancelInteraction();
        } finally {
            running.remove(id);
        }
    }

    private void fire(S source, P player, NativePlatform.ToolStack stack, Tool tool, PowerToolBinding binding,
                      Map<String, String> values) {
        UUID id = platform.id(player);
        boolean bypass = allowed(player, "allium.powertool.bypass");
        var uses = tool.actions().parameters().uses();
        boolean spend = binding.consumeUse() && uses.isLimited() && !(bypass && uses.bypassable());
        long now = clock.getAsLong();
        int left = tool.remaining();
        long recharge = tool.rechargeAt();
        if (spend) {
            if (stack.count() > 1 && uses.requireSingleItem()) {
                NativeMessages.say(platform, source, "tool.powertool.single-item", "{prefix} &cHold a single item.");
                return;
            }
            if (recharge > 0 && recharge <= now && uses.rechargeMillis() > 0) {
                long restored = 1 + (now - recharge) / uses.rechargeMillis();
                left = (int) Math.min(uses.max(), left + restored);
                recharge = left >= uses.max() ? 0 : recharge + restored * uses.rechargeMillis();
            }
            if (left <= 0) {
                if (recharge > now) waitMessage(source, player, recharge - now);
                else NativeMessages.say(platform, source, "tool.powertool.no-uses", "{prefix} &cThis powertool has no uses remaining.");
                return;
            }
        }
        if (!bypass && binding.hasCooldown()) {
            long remaining = cooldowns.remainingMillis(id, tool.id(), tool.instance(), binding.trigger(), "binding",
                    binding.cooldownScope(), binding.cooldownId());
            if (remaining > 0) { waitMessage(source, player, remaining); return; }
        }
        boolean fired = false;
        String original = stack.binding();
        int index = 0;
        for (var action : binding.actions()) {
            String slot = Integer.toString(++index);
            long remaining = bypass || !action.hasCooldown() ? 0 : cooldowns.remainingMillis(id, tool.id(), tool.instance(),
                    binding.trigger(), slot, action.cooldownScope(), action.cooldownId());
            if (remaining > 0) waitMessage(source, player, remaining);
            boolean success = remaining == 0 && allowed(player, action.requirePermission())
                    && dispatch(source, player, tool, binding, action, values);
            if (!success && action.required()) return;
            if (!success) continue;
            fired = true;
            if (!bypass) cooldowns.setCooldown(id, tool.id(), tool.instance(), binding.trigger(), slot,
                    action.cooldownScope(), action.cooldownId(), action.cooldownMillis());
        }
        if (!fired) return;
        if (!bypass) cooldowns.setCooldown(id, tool.id(), tool.instance(), binding.trigger(), "binding",
                binding.cooldownScope(), binding.cooldownId(), binding.cooldownMillis());
        if (spend && stack.count() > 0 && Objects.equals(original, stack.binding())) {
            if (--left == 0 && uses.consumeOnEmpty()) {
                stack.consume();
                if (stack.count() == 0) return;
                left = uses.max();
                recharge = 0;
            } else if (uses.rechargeMillis() > 0 && recharge == 0) recharge = now + uses.rechargeMillis();
            stack.bind(store.encode(stack.itemId(), tool.charges(left, recharge)));
        }
    }

    private void waitMessage(S source, P player, long remaining) {
        NativeConfig config = platform.config(source);
        String[] args = {"{time}", PowerToolDurations.formatMillis(remaining)};
        platform.sendActionBar(player, config.actionBar("tool.powertool.cooldown", "&cRecharging: &f{time}", args));
        platform.playMessageSound(player, config.message("tool.powertool.cooldown", "", args));
    }

    private boolean dispatch(S source, P player, Tool tool, PowerToolBinding binding, PowerToolAction action,
                             Map<String, String> values) {
        String value = PowerToolSecurity.applyPlaceholders(action.value(), values);
        if (!action.hasDelay()) return run(source, player, action, value);
        if (queue.size() >= 4096 || !platform.supportsTimedActionBar()) return false;
        UUID id = platform.id(player);
        queue.add(new Delayed(tick + action.delayTicks(), order++, id, () -> {
            S current = platform.sourceOf(player);
            if (current == null || !enabled(current) || disabled.contains(id) || !mayUse(player, tool, binding)
                    || !allowed(player, action.requirePermission()) || NativeCommands.findById(platform, current, id) != player) return;
            if (tool.name() != null) {
                var saved = store.get(tool.name());
                if (saved == null || !saved.enabled() || !saved.actions().equals(tool.actions())) return;
            }
            run(current, player, action, value);
        }));
        return true;
    }

    private boolean run(S source, P player, PowerToolAction action, String value) {
        try {
            switch (action.type()) {
                case "command", "console" -> {
                    String command = PowerToolSecurity.cleanCommand(value);
                    if (!action.isConsoleExecution()) return platform.runAs(player, command);
                    if (!allowedConsole(platform.config(source), command)) {
                        NativeMessages.say(platform, source, "tool.powertool.console-blocked", "{prefix} &cBlocked console command: {command}",
                                "{command}", command);
                        return false;
                    }
                    Integer result = platform.runAsServer(source, command);
                    return result != null && result > 0;
                }
                case "message" -> platform.send(player, NativeConfig.formatColors(value));
                case "actionbar" -> platform.sendActionBar(player, NativeConfig.formatColors(value));
                case "sound" -> {
                    String[] parts = value.split("\\s+");
                    float volume = parts.length > 1 ? Float.parseFloat(parts[1]) : 1;
                    float pitch = parts.length > 2 ? Float.parseFloat(parts[2]) : 1;
                    if (!Float.isFinite(volume) || !Float.isFinite(pitch)) return false;
                    platform.playSound(player, parts[0], Math.min(16, Math.max(0, volume)), Math.min(2, Math.max(0, pitch)));
                }
                default -> { return false; }
            }
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
