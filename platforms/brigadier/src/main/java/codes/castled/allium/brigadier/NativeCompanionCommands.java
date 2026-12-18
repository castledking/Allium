package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * {@code /tppet} and {@code /tpent} ({@code /tpe}, {@code /tpmob} ...) on native Fabric and NeoForge,
 * as on Paper: the command turns selection on, right-clicking selects or deselects (your own tamed
 * pets, or any entity), and the selection follows you when you teleport. Native servers have no
 * teleport event, so the tick watch treats a world change, or moving more than 10 blocks in one tick,
 * as the jump. Companions move through vanilla's {@code /tp} and glow through the glowing effect.
 */
public final class NativeCompanionCommands {
    static final String PET_PERMISSION = "allium.tppet", ENTITY_PERMISSION = "allium.tpmob";
    private static final double JUMP_SQUARED = 100.0, EXPIRE_SQUARED = 900.0;

    /** One right-clicked entity, as the loader saw it. */
    public static final class Click {
        public final UUID entity;
        public final String type;
        public final boolean player;
        public final UUID tamedOwner;

        public Click(UUID entity, String type, boolean player, UUID tamedOwner) {
            this.entity = entity;
            this.type = type;
            this.player = player;
            this.tamedOwner = tamedOwner;
        }
    }

    static final class Selection {
        final UUID owner;
        boolean petMode;
        boolean entityMode;
        final LinkedHashSet<UUID> pets = new LinkedHashSet<UUID>();
        final LinkedHashSet<UUID> entities = new LinkedHashSet<UUID>();
        Homes.Position start;
        Homes.Position last;

        Selection(UUID owner, Homes.Position start) {
            this.owner = owner;
            this.start = start;
            this.last = start;
        }

        boolean empty() {
            return pets.isEmpty() && entities.isEmpty();
        }
    }

    private static final Map<UUID, Selection> SELECTIONS = new ConcurrentHashMap<UUID, Selection>();

    private NativeCompanionCommands() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> pet = toggleCommand(platform, "allium:tppet", PET_PERMISSION, true, onlinePlayers);
        NativeCommandTree.register(dispatcher, pet, "tppet");
        LiteralArgumentBuilder<S> entity = toggleCommand(platform, "allium:tpent", ENTITY_PERMISSION, false, onlinePlayers);
        NativeCommandTree.register(dispatcher, entity, "tpent", "tpentity", "tpmob", "teleportmob", "tpm", "tpe");
    }

    private static <S, P> LiteralArgumentBuilder<S> toggleCommand(NativePlatform<S, P> platform, String literal,
                                                                  String permission, final boolean pets,
                                                                  SuggestionProvider<S> onlinePlayers) {
        return LiteralArgumentBuilder.<S>literal(literal)
                .requires(platform.operatorPermission(permission))
                .executes(ctx -> toggle(platform, ctx.getSource(), null, pets))
                .then(RequiredArgumentBuilder.<S, String>argument("player", StringArgumentType.word())
                        .requires(platform.operatorPermission(permission + ".others"))
                        .suggests(onlinePlayers)
                        .executes(ctx -> toggle(platform, ctx.getSource(),
                                StringArgumentType.getString(ctx, "player"), pets)));
    }

    static <S, P> int toggle(NativePlatform<S, P> platform, S source, String who, boolean pets) {
        P actor = platform.playerOrNull(source);
        P target;
        if (who == null) {
            target = NativeCommands.requirePlayer(platform, source);
            if (target == null) return 0;
        } else {
            target = NativeCommands.resolvePlayer(platform, source, who);
            if (target == null) return 0;
        }
        if (!platform.supportsCompanions()) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
            return 0;
        }
        String permission = pets ? PET_PERMISSION : ENTITY_PERMISSION;
        if (!NativePermissions.has(platform.id(target), permission, platform.isGamemasterPlayer(target))) {
            selectionSay(platform, source, "Permission denied.");
            return 0;
        }
        UUID id = platform.id(target);
        Selection selection = SELECTIONS.get(id);
        if (selection == null) {
            selection = new Selection(id, platform.positionOf(target));
            SELECTIONS.put(id, selection);
        }
        boolean wasEnabled = pets ? selection.petMode : selection.entityMode;
        if (pets) selection.petMode = !wasEnabled;
        else selection.entityMode = !wasEnabled;
        if (wasEnabled) {
            LinkedHashSet<UUID> removed = pets ? selection.pets : selection.entities;
            for (UUID entity : removed) glow(platform, source, entity, false);
            removed.clear();
        }
        String text = (pets ? "Pet" : "Entity") + " selection " + (wasEnabled ? "disabled." : "enabled. Right-click to select.");
        tell(platform, source, target, "teleport.selection", "{prefix} &e{message}", "{message}", text);
        if (actor == null || !platform.id(actor).equals(id)) selectionSay(platform, source,
                "Selection mode updated for " + platform.name(target) + ".");
        if (!selection.petMode && !selection.entityMode) clear(platform, source, selection);
        return 1;
    }

    /** A main-hand right-click from the loader: toggles that entity in the clicker's selection. */
    public static <S, P> boolean click(NativePlatform<S, P> platform, S source, P clicker, Click clicked) {
        if (clicker == null || clicked == null || clicked.player) return false;
        Selection selection = SELECTIONS.get(platform.id(clicker));
        if (selection == null || !selection.petMode && !selection.entityMode) return false;
        boolean pet = selection.petMode && platform.id(clicker).equals(clicked.tamedOwner);
        if (!pet && !selection.entityMode) return false;
        String permission = pet ? PET_PERMISSION : ENTITY_PERMISSION;
        if (!NativePermissions.has(platform.id(clicker), permission, platform.isGamemasterPlayer(clicker))) return false;
        LinkedHashSet<UUID> selected = pet ? selection.pets : selection.entities;
        if (selected.remove(clicked.entity)) {
            if (!selection.pets.contains(clicked.entity) && !selection.entities.contains(clicked.entity)) {
                glow(platform, source, clicked.entity, false);
            }
            selectionSay(platform, source, "Deselected " + display(clicked.type) + ".");
            return true;
        }
        int max = maxSelection(platform, source, clicker, pet);
        if (selected.size() >= max) {
            selectionSay(platform, source, "Selection limit: " + max);
            return true;
        }
        selected.add(clicked.entity);
        glow(platform, source, clicked.entity, true);
        selectionSay(platform, source, "Selected " + display(clicked.type) + ".");
        return true;
    }

    /**
     * Each tick: forget players who left, clear selections walked more than 30 blocks from where they
     * started, and bring companions along when the owner jumps.
     */
    public static <S, P> void tick(NativePlatform<S, P> platform, S console) {
        if (SELECTIONS.isEmpty()) return;
        Map<UUID, P> online = new java.util.HashMap<UUID, P>();
        for (P player : platform.onlinePlayers(console)) online.put(platform.id(player), player);
        for (Selection selection : new java.util.ArrayList<Selection>(SELECTIONS.values())) {
            P owner = online.get(selection.owner);
            if (owner == null) {
                clear(platform, console, selection);
                continue;
            }
            Homes.Position now = platform.positionOf(owner);
            if (now == null) continue;
            if (selection.last == null) {
                selection.start = now;
                selection.last = now;
                continue;
            }
            boolean jumped = !now.world.equals(selection.last.world)
                    || distanceSquared(now, selection.last) > JUMP_SQUARED;
            selection.last = now;
            if (jumped) {
                if (selection.empty()) clear(platform, console, selection);
                else move(platform, platform.sourceOf(owner) == null ? console : platform.sourceOf(owner), owner, selection, now);
            } else if (selection.start != null && now.world.equals(selection.start.world)
                    && distanceSquared(now, selection.start) > EXPIRE_SQUARED
                    && !NativePermissions.has(selection.owner, "allium.admin", platform.isGamemasterPlayer(owner))) {
                clear(platform, console, selection);
            }
        }
    }

    /** {@code /tphere} with no target: bring the selection here instead, as on Paper. */
    static <S, P> boolean moveHere(NativePlatform<S, P> platform, S source, P player) {
        Selection selection = SELECTIONS.get(platform.id(player));
        if (selection == null || selection.empty()) return false;
        Homes.Position here = platform.positionOf(player);
        if (here == null) return false;
        move(platform, source, player, selection, here);
        return true;
    }

    private static <S, P> void move(NativePlatform<S, P> platform, S source, P owner, Selection selection,
                                    Homes.Position destination) {
        SELECTIONS.remove(selection.owner, selection);
        boolean petsAllowed = NativePermissions.has(selection.owner, PET_PERMISSION, platform.isGamemasterPlayer(owner));
        boolean entitiesAllowed = NativePermissions.has(selection.owner, ENTITY_PERMISSION, platform.isGamemasterPlayer(owner));
        LinkedHashSet<UUID> ids = new LinkedHashSet<UUID>(selection.pets);
        ids.addAll(selection.entities);
        int moved = 0;
        for (UUID id : ids) {
            boolean allowed = petsAllowed && selection.pets.contains(id) || entitiesAllowed && selection.entities.contains(id);
            glow(platform, source, id, false);
            if (!allowed) continue;
            String command = String.format(Locale.ROOT, "execute in %s run tp %s %.2f %.2f %.2f",
                    destination.world, id, destination.x, destination.y, destination.z);
            try {
                Integer result = platform.runAsServer(source, command);
                if (result != null && result > 0) moved++;
            } catch (RuntimeException refused) {
                // The game refused one companion (unloaded or gone); the rest still move.
            }
        }
        selectionSay(platform, source, "Teleported " + moved + " selected companion(s); selection disabled.");
    }

    private static <S, P> void clear(NativePlatform<S, P> platform, S source, Selection selection) {
        if (!SELECTIONS.remove(selection.owner, selection)) return;
        LinkedHashSet<UUID> ids = new LinkedHashSet<UUID>(selection.pets);
        ids.addAll(selection.entities);
        for (UUID id : ids) glow(platform, source, id, false);
    }

    private static <S, P> void glow(NativePlatform<S, P> platform, S source, UUID entity, boolean on) {
        try {
            platform.runAsServer(source, on
                    ? "effect give " + entity + " minecraft:glowing 999999 0 true"
                    : "effect clear " + entity + " minecraft:glowing");
        } catch (RuntimeException refused) {
            // Unloaded or gone: nothing to light up.
        }
    }

    /** As on Paper: the configured cap, lowered by the highest {@code <permission>.<n>} held. */
    static <S, P> int maxSelection(NativePlatform<S, P> platform, S source, P owner, boolean pets) {
        int configured = Math.max(1, Math.min(1000, platform.config(source).raw()
                .getInt("teleport.entity-limits." + (pets ? "tppet-max" : "tpe-max"), pets ? 10 : 50)));
        String permission = pets ? PET_PERMISSION : ENTITY_PERMISSION;
        UUID id = platform.id(owner);
        if (platform.isGamemasterPlayer(owner)
                || NativePermissions.has(id, "allium.admin", false)
                || NativePermissions.has(id, permission + ".*", false)) return configured;
        int highest = 0;
        for (int i = 1; i <= Math.min(configured, 100); i++) {
            if (NativePermissions.has(id, permission + "." + i, false)) highest = i;
        }
        return highest > 0 ? Math.min(highest, configured) : configured;
    }

    private static double distanceSquared(Homes.Position a, Homes.Position b) {
        double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static String display(String type) {
        if (type == null) return "entity";
        int colon = type.lastIndexOf(':');
        return (colon >= 0 ? type.substring(colon + 1) : type).toUpperCase(Locale.ROOT);
    }

    private static <S, P> void selectionSay(NativePlatform<S, P> platform, S source, String text) {
        say(platform, source, "teleport.selection", "{prefix} &e{message}", "{message}", text);
    }

    static Map<UUID, Selection> selections() {
        return SELECTIONS;
    }

    /** Forgets every selection; for tests. */
    static void reset() {
        SELECTIONS.clear();
    }
}
