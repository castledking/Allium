package codes.castled.allium.update.paper;

import codes.castled.allium.text.AdventureText;
import codes.castled.allium.update.ChangelogView;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The changelog as a Paper dialog (Paper 1.21.7+ with a 1.21.6+ client): the notes in a scrolling
 * body, one block per release, and the buttons in two columns. Loaded by reflection, so Spigot and
 * older Paper never see it.
 */
@SuppressWarnings("UnstableApiUsage")
public final class PaperChangelogDialog {

    /** Minecraft 1.21.6, the first client with dialogs. */
    private static final int FIRST_DIALOG_PROTOCOL = 771;
    private static final int BODY_WIDTH = 320;
    private static final int BUTTON_WIDTH = 150;

    private PaperChangelogDialog() {
    }

    /** Shows {@code view}; false when this client cannot show dialogs. */
    public static boolean show(Player player, ChangelogView view) {
        if (!supports(player)) return false;
        List<ActionButton> actions = new ArrayList<>();
        ActionButton exit = null;
        for (ChangelogView.Button button : view.buttons()) {
            ActionButton.Builder builder = ActionButton.builder(AdventureText.parse(button.label())).width(BUTTON_WIDTH);
            if (button.hover() != null && !button.hover().isEmpty()) builder.tooltip(AdventureText.parse(button.hover()));
            if (button.command() != null) builder.action(DialogAction.staticAction(ClickEvent.runCommand(button.command())));
            else if (button.url() != null) builder.action(DialogAction.staticAction(ClickEvent.openUrl(button.url())));
            if (button.closes() && exit == null) exit = builder.build();
            else actions.add(builder.build());
        }
        if (actions.isEmpty() && exit == null) {
            exit = ActionButton.builder(Component.text("OK")).width(BUTTON_WIDTH).build();
        }
        DialogBase base = DialogBase.builder(AdventureText.parse(view.title()))
                .externalTitle(Component.text("Allium"))
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(body(view))
                .build();
        DialogType type;
        if (actions.isEmpty()) {
            type = DialogType.notice(exit);
        } else {
            var multi = DialogType.multiAction(actions).columns(actions.size() == 1 ? 1 : 2);
            if (exit != null) multi.exitAction(exit);
            type = multi.build();
        }
        player.showDialog(Dialog.create(builder -> builder.empty().base(base).type(type)));
        return true;
    }

    /** One text block per release, so each gets its own spacing. */
    static List<DialogBody> body(ChangelogView view) {
        List<DialogBody> body = new ArrayList<>();
        TextComponent.Builder block = null;
        for (ChangelogView.Line line : view.lines()) {
            if (line.style() == ChangelogView.Style.RELEASE && block != null) {
                body.add(DialogBody.plainMessage(block.build(), BODY_WIDTH));
                block = null;
            }
            if (block == null) block = Component.text();
            else block.append(Component.newline());
            block.append(component(line));
        }
        if (block != null) body.add(DialogBody.plainMessage(block.build(), BODY_WIDTH));
        return body;
    }

    static Component component(ChangelogView.Line line) {
        if (line.formatted()) return AdventureText.parse(line.plain());
        TextComponent.Builder out = Component.text();
        if (line.style() == ChangelogView.Style.BULLET) {
            out.append(Component.text("  ".repeat(line.depth()) + (line.depth() == 0 ? "• " : "◦ "), NamedTextColor.DARK_GRAY));
        }
        for (ChangelogView.Run run : line.runs()) {
            Component text = Component.text(run.text(), color(line.style(), run));
            if (run.bold() || line.style() == ChangelogView.Style.HEADING) text = text.decorate(TextDecoration.BOLD);
            if (line.style() == ChangelogView.Style.SUBTITLE || line.style() == ChangelogView.Style.NOTE) text = text.decorate(TextDecoration.ITALIC);
            out.append(text);
        }
        return out.build();
    }

    private static NamedTextColor color(ChangelogView.Style style, ChangelogView.Run run) {
        if (run.code()) return NamedTextColor.AQUA;
        if (run.bold()) return NamedTextColor.YELLOW;
        return switch (style) {
            case HEADING -> NamedTextColor.GOLD;
            case BULLET -> NamedTextColor.WHITE;
            case SUBTITLE, NOTE -> NamedTextColor.DARK_GRAY;
            default -> NamedTextColor.GRAY;
        };
    }

    /** The client is 1.21.6+: through ViaVersion when it is installed, else the server's own version. */
    static boolean supports(Player player) {
        try {
            var via = Bukkit.getPluginManager().getPlugin("ViaVersion");
            if (via != null && via.isEnabled()) {
                Class<?> entry = Class.forName("com.viaversion.viaversion.api.Via", true, via.getClass().getClassLoader());
                var getApi = entry.getMethod("getAPI");
                Object api = getApi.invoke(null);
                return (int) getApi.getReturnType().getMethod("getPlayerVersion", UUID.class).invoke(api, player.getUniqueId()) >= FIRST_DIALOG_PROTOCOL;
            }
            if (Bukkit.spigot().getConfig().getBoolean("settings.bungeecord")) return false;
            return Bukkit.getUnsafe().getProtocolVersion() >= FIRST_DIALOG_PROTOCOL;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
