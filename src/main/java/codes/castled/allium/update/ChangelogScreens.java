package codes.castled.allium.update;

import codes.castled.allium.text.SpigotComponents;
import codes.castled.allium.text.TextFormatter;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Shows a {@link ChangelogView}: as a Paper dialog where the server and client support one
 * (Minecraft 1.21.6+ on Paper 1.21.7+), otherwise as a written book, otherwise in chat. The console
 * always gets chat lines.
 */
final class ChangelogScreens {

    private static final String PAPER_DIALOG = "codes.castled.allium.update.paper.PaperChangelogDialog";
    /** Book pages are 14 lines of roughly 19 characters; keep a margin for wide letters. */
    private static final int PAGE_LINES = 13;
    private static final int LINE_CHARS = 18;
    private static final int MAX_PAGES = 100;

    private static volatile Method dialog;
    private static volatile boolean dialogChecked;

    private ChangelogScreens() {
    }

    static void show(CommandSender viewer, ChangelogView view, Logger logger) {
        if (viewer instanceof Player player) {
            if (dialog(player, view, logger)) return;
            if (book(player, view)) return;
        }
        chat(viewer, view);
    }

    private static boolean dialog(Player player, ChangelogView view, Logger logger) {
        Method show = dialogMethod();
        if (show == null) return false;
        try {
            return (boolean) show.invoke(null, player, view);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
            logger.log(Level.FINE, "The changelog dialog could not open; using a book.", failed);
            return false;
        }
    }

    private static Method dialogMethod() {
        if (!dialogChecked) {
            synchronized (ChangelogScreens.class) {
                if (!dialogChecked) {
                    try {
                        Class.forName("io.papermc.paper.dialog.Dialog");
                        dialog = Class.forName(PAPER_DIALOG).getMethod("show", Player.class, ChangelogView.class);
                    } catch (ReflectiveOperationException | LinkageError unavailable) {
                        dialog = null;
                    }
                    dialogChecked = true;
                }
            }
        }
        return dialog;
    }

    // --- Chat ---

    static void chat(CommandSender viewer, ChangelogView view) {
        List<BaseComponent[]> lines = new ArrayList<>();
        lines.add(formatted("&8&m                                        "));
        lines.add(formatted(view.title()));
        for (ChangelogView.Line line : view.lines()) lines.add(line(line));
        List<BaseComponent> row = new ArrayList<>();
        for (ChangelogView.Button button : view.buttons()) {
            if (button.closes()) continue;
            if (!row.isEmpty()) row.add(new TextComponent(" "));
            row.add(button(button, "[" , "]"));
        }
        if (!row.isEmpty()) lines.add(row.toArray(new BaseComponent[0]));
        lines.add(formatted("&8&m                                        "));
        for (BaseComponent[] components : lines) {
            if (viewer instanceof Player player) player.spigot().sendMessage(components);
            else viewer.sendMessage(TextComponent.toPlainText(components));
        }
    }

    // --- Book ---

    private static boolean book(Player player, ChangelogView view) {
        try {
            ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
            if (!(book.getItemMeta() instanceof BookMeta meta)) return false;
            meta.setTitle("Allium");
            meta.setAuthor("Allium");
            for (BaseComponent[] page : pages(view)) meta.spigot().addPage(page);
            book.setItemMeta(meta);
            player.openBook(book);
            return true;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    static List<BaseComponent[]> pages(ChangelogView view) {
        List<BaseComponent[]> pages = new ArrayList<>();
        List<BaseComponent> page = new ArrayList<>();
        int used = 0;
        List<ChangelogView.Line> lines = new ArrayList<>();
        lines.add(new ChangelogView.Line(ChangelogView.Style.RELEASE, 0, List.of(new ChangelogView.Run(view.title(), false, false)), true));
        lines.addAll(view.lines());
        for (ChangelogView.Line line : lines) {
            for (ChangelogView.Line piece : split(line)) {
                int height = height(piece);
                if (used > 0 && used + height > PAGE_LINES) {
                    pages.add(page.toArray(new BaseComponent[0]));
                    page = new ArrayList<>();
                    used = 0;
                    if (pages.size() >= MAX_PAGES - 1) break;
                }
                for (BaseComponent component : line(piece)) page.add(component);
                page.add(new TextComponent("\n"));
                used += height;
            }
        }
        List<BaseComponent> actions = new ArrayList<>();
        for (ChangelogView.Button button : view.buttons()) {
            if (button.closes()) continue;
            actions.add(button(button, "» ", ""));
            actions.add(new TextComponent("\n\n"));
        }
        if (!actions.isEmpty()) {
            if (used + actions.size() > PAGE_LINES && !page.isEmpty()) {
                pages.add(page.toArray(new BaseComponent[0]));
                page = new ArrayList<>();
            } else if (!page.isEmpty()) {
                page.add(new TextComponent("\n"));
            }
            page.addAll(actions);
        }
        if (!page.isEmpty()) pages.add(page.toArray(new BaseComponent[0]));
        return pages.size() > MAX_PAGES ? pages.subList(0, MAX_PAGES) : pages;
    }

    /** Splits a line too tall for one page at word boundaries. */
    private static List<ChangelogView.Line> split(ChangelogView.Line line) {
        int budget = (PAGE_LINES - 1) * LINE_CHARS;
        if (line.formatted() || line.plain().length() <= budget) return List.of(line);
        List<ChangelogView.Line> out = new ArrayList<>();
        List<ChangelogView.Run> current = new ArrayList<>();
        int size = 0;
        for (ChangelogView.Run run : line.runs()) {
            String rest = run.text();
            while (!rest.isEmpty()) {
                int room = budget - size;
                if (rest.length() <= room) {
                    current.add(new ChangelogView.Run(rest, run.bold(), run.code()));
                    size += rest.length();
                    break;
                }
                int cut = rest.lastIndexOf(' ', room);
                if (cut <= 0) cut = Math.max(1, room);
                current.add(new ChangelogView.Run(rest.substring(0, cut), run.bold(), run.code()));
                out.add(new ChangelogView.Line(line.style(), line.depth(), current, false));
                current = new ArrayList<>();
                size = 0;
                rest = rest.substring(cut).trim();
            }
        }
        if (!current.isEmpty()) out.add(new ChangelogView.Line(line.style(), line.depth(), current, false));
        return out;
    }

    private static int height(ChangelogView.Line line) {
        int chars = line.formatted() ? TextFormatter.parse(line.plain()).toPlainText().length() : line.plain().length() + 2 + line.depth() * 2;
        return Math.max(1, (chars + LINE_CHARS - 1) / LINE_CHARS);
    }

    // --- Shared ---

    static BaseComponent[] line(ChangelogView.Line line) {
        if (line.formatted()) return formatted(line.plain());
        List<BaseComponent> out = new ArrayList<>();
        if (line.style() == ChangelogView.Style.BULLET) {
            TextComponent bullet = new TextComponent("  ".repeat(line.depth()) + (line.depth() == 0 ? "• " : "◦ "));
            bullet.setColor(ChatColor.DARK_GRAY);
            out.add(bullet);
        }
        for (ChangelogView.Run run : line.runs()) {
            TextComponent text = new TextComponent(run.text());
            text.setColor(color(line.style(), run));
            text.setBold(run.bold() || line.style() == ChangelogView.Style.HEADING);
            text.setItalic(line.style() == ChangelogView.Style.SUBTITLE || line.style() == ChangelogView.Style.NOTE);
            out.add(text);
        }
        return out.toArray(new BaseComponent[0]);
    }

    private static ChatColor color(ChangelogView.Style style, ChangelogView.Run run) {
        if (run.code()) return ChatColor.AQUA;
        if (run.bold()) return ChatColor.YELLOW;
        return switch (style) {
            case HEADING -> ChatColor.GOLD;
            case BULLET -> ChatColor.WHITE;
            case SUBTITLE, NOTE -> ChatColor.DARK_GRAY;
            default -> ChatColor.GRAY;
        };
    }

    private static BaseComponent button(ChangelogView.Button button, String before, String after) {
        TextComponent out = new TextComponent();
        for (BaseComponent part : formatted(before + button.label() + after)) out.addExtra(part);
        if (button.hover() != null && !button.hover().isEmpty()) {
            out.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(formatted(button.hover()))));
        }
        if (button.command() != null) out.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, button.command()));
        else if (button.url() != null) out.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, button.url()));
        return out;
    }

    private static BaseComponent[] formatted(String text) {
        return SpigotComponents.of(TextFormatter.parse(text));
    }
}
