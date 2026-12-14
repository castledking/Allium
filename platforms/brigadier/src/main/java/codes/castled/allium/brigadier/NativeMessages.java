package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativePermissions;
import codes.castled.allium.portable.NativeSay;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.SilentActions;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;

/**
 * Localized replies for the native commands. Keys are the Paper plugin's lang keys, so a server's
 * {@code lang/<locale>.yml} gives the same prefix, colours, wording and {@code [sound]} on every
 * platform; the fallback is used only when the lang file has no such key.
 */
final class NativeMessages {
    private NativeMessages() {}

    static <S, P> LiteralArgumentBuilder<S> silentFlag(NativePlatform<S, P> platform, Command<S> action) {
        return LiteralArgumentBuilder.<S>literal(SilentActions.FLAG)
                .requires(platform.operatorDefault(source -> NativeHelpCommands.permitted(platform, source, SilentActions.PERMISSION)))
                .executes(action);
    }

    /** Answers the command's sender: a player hears the sound too, the console gets plain text. */
    static <S, P> void say(NativePlatform<S, P> platform, S source, String key, String fallback, String... placeholders) {
        NativeConfig.Message message = platform.config(source).messageExpanded(key, fallback,
                template -> platform.expandPlaceholders(source, template), placeholders);
        P player = platform.playerOrNull(source);
        if (player != null) {
            platform.tell(player, message);
        } else if (message.text != null && !message.text.isEmpty()) {
            platform.reply(source, message.text.replaceAll("§.", ""));
        }
    }

    /** Tells {@code player}, who may not be the sender. */
    static <S, P> void tell(NativePlatform<S, P> platform, S source, P player, String key, String fallback,
                            String... placeholders) {
        if (player == null) return;
        S context = platform.sourceOf(player);
        // The player's own language file when settings.per-player-locale is on.
        platform.tell(player, platform.config(context).messageExpanded(key, fallback,
                template -> platform.expandPlaceholders(context, template), placeholders));
    }

    /**
     * Tells {@code target} what the sender did to them, following {@code -s} and
     * {@code verbose-receive-messages} ({@link SilentActions}): nothing for a silent action, else
     * {@code key}, or its {@code <key>-by} twin naming the staff member ({@code namedFallback} when
     * the lang file lacks it).
     */
    static <S, P> void notifyTarget(NativePlatform<S, P> platform, S source, P target, boolean self, boolean silent,
                                    String key, String fallback, String namedFallback, String... placeholders) {
        if (target == null) return;
        boolean bypass = !self && silent
                && NativePermissions.has(platform.id(target), SilentActions.BYPASS, platform.isGamemasterPlayer(target));
        boolean verbose = platform.config(source).raw().getBoolean(SilentActions.CONFIG_KEY, false);
        switch (SilentActions.notice(self, silent, bypass, verbose)) {
            case NONE:
                return;
            case PLAIN:
                tell(platform, source, target, key, fallback, placeholders);
                return;
            default:
                P actor = platform.playerOrNull(source);
                String staff = actor == null ? "Console" : platform.name(actor);
                tell(platform, source, target, SilentActions.namedKey(key), namedFallback,
                        SilentActions.withStaff(staff, placeholders));
        }
    }

    /** A {@link NativeSay} answering the sender; text the lang file lacks is shown after the prefix. */
    static <S, P> NativeSay sayer(final NativePlatform<S, P> platform, final S source) {
        return new NativeSay() {
            @Override
            public void say(String key, String text, String... placeholders) {
                NativeMessages.say(platform, source, key, "{prefix} &f" + text, placeholders);
            }
        };
    }

    /** A {@link NativeSay} telling {@code player}. */
    static <S, P> NativeSay teller(final NativePlatform<S, P> platform, final S source, final P player) {
        return new NativeSay() {
            @Override
            public void say(String key, String text, String... placeholders) {
                NativeMessages.tell(platform, source, player, key, "{prefix} &f" + text, placeholders);
            }
        };
    }

    /** Sends a finished line to the sender: clickable for a player, plain text for the console. */
    static <S, P> void line(NativePlatform<S, P> platform, S source, NativeText text) {
        P player = platform.playerOrNull(source);
        if (player != null) {
            platform.send(player, text);
        } else {
            platform.reply(source, text.plain().replaceAll("\u00a7.", ""));
        }
    }

    static <S, P> void line(NativePlatform<S, P> platform, S source, String text) {
        line(platform, source, NativeText.of(text));
    }

    /** The text of a localized message, for lines that are assembled further. */
    static <S, P> String text(NativePlatform<S, P> platform, S source, String key, String fallback, String... placeholders) {
        return platform.config(source).messageExpanded(key, fallback,
                template -> platform.expandPlaceholders(source, template), placeholders).text;
    }
}
