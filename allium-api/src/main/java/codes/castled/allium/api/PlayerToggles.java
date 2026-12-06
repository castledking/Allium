package codes.castled.allium.api;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;

/** Bukkit service for the settings command and addons that present or add player toggles. */
public interface PlayerToggles {
    record Definition(String id, @Nullable String shortLabel, String label, String help, boolean defaultValue,
                      Predicate<Player> available) {}

    record View(String id, String commandKey, String label, String help, boolean enabled) {}

    enum Outcome { APPLIED, UNCHANGED, DENIED, UNAVAILABLE, FAILED }

    record Result(Outcome outcome, @Nullable Boolean enabled) {}

    /** Registry IDs must use the owning plugin's lowercase namespace. The override survives unregistration. */
    AutoCloseable register(Plugin owner, Definition definition);

    /** On the player's owning thread, returns accessible settings with their last saved values. */
    List<View> list(Player player);

    /** On the player's owning thread, requests a value or flips it when requested is null. Completion may be asynchronous. */
    CompletionStage<Result> set(Player player, String key, @Nullable Boolean requested);
}
