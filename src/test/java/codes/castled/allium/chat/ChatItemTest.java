package codes.castled.allium.chat;

import codes.castled.allium.PluginStart;
import codes.castled.allium.core.ModuleManager;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.ModerationService;
import codes.castled.allium.moderation.StaffSpyService;
import codes.castled.allium.placeholder.AlliumPlaceholders;
import codes.castled.allium.module.ModerationModule;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.util.AlliumLogger;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** chat.item: [item] shows the held item, with its tooltip, in chat; chat.tokens: [ping] and others become text; chat.inventory: [inv] and [ender]. */
class ChatItemTest {

    private static final Set<String> RECEIVER = Set.of(
            "allium.channel.join.default.read", "allium.channel.join.default.write",
            ChatService.RECEIVE_LOCAL, ChatService.RECEIVE_SHOUT);

    private final YamlConfiguration config = new YamlConfiguration();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final Set<String> alicePerms = new HashSet<>(Set.of(
            "allium.channel.join.default.read", "allium.channel.join.default.write", ChatItemSettings.PERMISSION));
    private final List<String> console = new ArrayList<>();
    private PluginStart plugin;
    private MessageManager messages;
    private PlayerInventory inventory;
    private Player alice;
    private Player bob;
    private AlliumPlaceholders placeholders;

    @BeforeEach
    void setUp() {
        plugin = mock(PluginStart.class);
        config.set("modules.chat", true);
        config.set("chat.channels.enabled", true);
        config.set("chat.item.enabled", true);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChatItemTest"));
        AlliumLogger log = new AlliumLogger(plugin);
        when(plugin.logger()).thenReturn(log);
        messages = mock(MessageManager.class);
        when(plugin.getMessageManager()).thenReturn(messages);

        Server server = mock(Server.class);
        ConsoleCommandSender consoleSender = mock(ConsoleCommandSender.class);
        doAnswer(call -> console.add(call.getArgument(0))).when(consoleSender).sendMessage(anyString());
        when(server.getConsoleSender()).thenReturn(consoleSender);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(plugin.getServer()).thenReturn(server);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        doAnswer(inv -> { ((Runnable) inv.getArgument(0)).run(); return TaskHandle.NONE; }).when(scheduler).runOnServer(any(Runnable.class));
        when(scheduler.repeatOnServer(any(), anyLong(), anyLong())).thenReturn(TaskHandle.NONE);
        when(plugin.getScheduler()).thenReturn(scheduler);

        World world = mock(World.class);
        alice = player("Alice", alicePerms, world);
        bob = player("Bob", RECEIVER, world);
        inventory = mock(PlayerInventory.class);
        when(alice.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(new ItemStack(Material.AIR));
        when(inventory.getItemInOffHand()).thenReturn(new ItemStack(Material.AIR));
        when(server.getOnlinePlayers()).thenAnswer(inv -> List.of(alice, bob));
        for (Player p : List.of(alice, bob)) when(server.getPlayer(p.getUniqueId())).thenReturn(p);

        ModerationModule moderation = mock(ModerationModule.class);
        when(moderation.isEnabled()).thenReturn(true);
        ModerationService service = mock(ModerationService.class);
        when(service.isMuteStateReady(any())).thenReturn(true);
        when(moderation.moderation()).thenReturn(service);
        when(moderation.spy()).thenReturn(new StaffSpyService(plugin));
        ModuleManager modules = mock(ModuleManager.class);
        when(modules.getModule("moderation")).thenReturn(moderation);
        when(plugin.getModuleManager()).thenReturn(modules);

        placeholders = mock(AlliumPlaceholders.class);
        when(plugin.getPlaceholders()).thenReturn(placeholders);
        when(placeholders.request(eq(alice), anyString())).thenAnswer(inv -> switch (inv.<String>getArgument(1)) {
            case "ping" -> "42";
            case "x" -> "1";
            case "y" -> "64";
            case "z" -> "-3";
            case "world" -> "world_nether";
            case "balance_display" -> "";
            default -> null;
        });
    }

    private static Player player(String name, Set<String> perms, World world) {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.spigot()).thenReturn(mock(Player.Spigot.class));
        when(player.hasPermission(anyString())).thenAnswer(inv -> perms.contains(inv.<String>getArgument(0)));
        when(player.canSee(any(Player.class))).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        return player;
    }

    /** A diamond sword as a server would describe it; ItemStack needs a server for its meta, so it is mocked. */
    private static ItemStack sword(String customName, int amount, int damage, List<String> lore) {
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class, withSettings().extraInterfaces(Damageable.class));
        Enchantment sharpness = mock(Enchantment.class);
        when(sharpness.getKey()).thenReturn(NamespacedKey.minecraft("sharpness"));
        when(sharpness.getMaxLevel()).thenReturn(5);
        Enchantment mending = mock(Enchantment.class);
        when(mending.getKey()).thenReturn(NamespacedKey.minecraft("mending"));
        when(mending.getMaxLevel()).thenReturn(1);
        Map<Enchantment, Integer> enchants = Map.of(sharpness, 5, mending, 1);
        when(item.getType()).thenReturn(Material.DIAMOND_SWORD);
        when(item.getAmount()).thenReturn(amount);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.getEnchantments()).thenReturn(enchants);
        when(item.clone()).thenReturn(item);
        when(meta.getEnchants()).thenReturn(enchants);
        when(meta.hasDisplayName()).thenReturn(customName != null);
        when(meta.getDisplayName()).thenReturn(customName);
        when(meta.hasLore()).thenReturn(!lore.isEmpty());
        when(meta.getLore()).thenReturn(lore);
        when(((Damageable) meta).hasDamage()).thenReturn(damage > 0);
        when(((Damageable) meta).getDamage()).thenReturn(damage);
        return item;
    }

    /** The /chatview id in the line's first click that runs one. */
    private static String viewId(String json) {
        List<BaseComponent> all = new ArrayList<>(List.of(ComponentSerializer.parse(json)));
        for (int i = 0; i < all.size(); i++) {
            BaseComponent node = all.get(i);
            if (node.getExtra() != null) all.addAll(node.getExtra());
            var click = node.getClickEvent();
            if (click != null && click.getValue().startsWith("/chatview ")) return click.getValue().substring("/chatview ".length());
        }
        return null;
    }

    private void view(ChatService chat, Player viewer, String id) {
        var context = mock(codes.castled.allium.command.BukkitCommandContext.class);
        when(context.sender()).thenReturn(viewer);
        when(context.label()).thenReturn("chatview");
        when(context.args()).thenReturn(new String[]{id});
        when(context.spec()).thenReturn(codes.castled.allium.command.spec.CoreCommandSpecs.CHAT_SPECS.stream()
                .filter(spec -> spec.canonicalName().equals("chatview")).findFirst().orElseThrow());
        chat.dispatch(context);
    }

    /** Windows the server made, with what was put in them. */
    private final List<org.bukkit.inventory.InventoryHolder> holders = new ArrayList<>();
    private final List<Map<Integer, ItemStack>> windows = new ArrayList<>();
    private final List<String> titles = new ArrayList<>();

    private void windows() {
        Server server = plugin.getServer();
        when(server.createInventory(any(), any(Integer.class), anyString())).thenAnswer(call -> {
            org.bukkit.inventory.Inventory window = mock(org.bukkit.inventory.Inventory.class);
            Map<Integer, ItemStack> items = new java.util.HashMap<>();
            doAnswer(set -> { items.put(set.getArgument(0), set.getArgument(1)); return null; }).when(window).setItem(any(Integer.class), any());
            when(window.getItem(any(Integer.class))).thenAnswer(get -> items.get(get.<Integer>getArgument(0)));
            when(window.getHolder()).thenReturn(call.getArgument(0));
            holders.add(call.getArgument(0));
            windows.add(items);
            titles.add(call.getArgument(2));
            return window;
        });
    }

    private ChatService chat() throws Exception {
        ChatRepository repo = mock(ChatRepository.class);
        when(repo.load(any(UUID.class))).thenAnswer(inv -> new ChatRepository.State(inv.getArgument(0), null, "default", Set.of("default"), 1));
        ChatService chat = new ChatService(plugin, repo, Runnable::run, null, null, clock::get);
        chat.enable();
        return chat;
    }

    private String lastLineFor(ChatService chat, Player viewer) {
        var lines = chat.history().visible(viewer.getUniqueId(), System.currentTimeMillis());
        return lines.get(lines.size() - 1).rendered().get(viewer.getUniqueId());
    }

    /** The colour of the text run that reads exactly {@code text}. */
    private static String colourOf(String json, String text) {
        List<BaseComponent> all = new ArrayList<>(List.of(ComponentSerializer.parse(json)));
        for (int i = 0; i < all.size(); i++) {
            BaseComponent node = all.get(i);
            if (node.getExtra() != null) all.addAll(node.getExtra());
            if (node instanceof net.md_5.bungee.api.chat.TextComponent t && t.getText().equals(text)) return node.getColor().getName();
        }
        return null;
    }

    /** The hover over the text run that reads exactly {@code text}, as plain text; null without one. */
    private static String hoverOf(String json, String text) {
        List<BaseComponent> all = new ArrayList<>(List.of(ComponentSerializer.parse(json)));
        for (int i = 0; i < all.size(); i++) {
            BaseComponent node = all.get(i);
            if (node.getExtra() != null) all.addAll(node.getExtra());
            if (node instanceof net.md_5.bungee.api.chat.TextComponent t && t.getText().equals(text)) {
                var hover = node.getHoverEvent();
                if (hover == null) return null;
                StringBuilder out = new StringBuilder();
                for (var content : hover.getContents()) {
                    if (content instanceof net.md_5.bungee.api.chat.hover.content.Text shown && shown.getValue() instanceof BaseComponent[] parts) {
                        out.append(BaseComponent.toPlainText(parts));
                    }
                }
                return out.toString();
            }
        }
        return null;
    }

    private static String plain(String json) {
        return BaseComponent.toPlainText(ComponentSerializer.parse(json));
    }

    @Test
    void itemShowsTheHeldItemWithItsTooltip() throws Exception {
        ItemStack held = sword("§bExcalibur", 1, 61, List.of("Forged in §6fire"));
        when(inventory.getItemInMainHand()).thenReturn(held);
        ChatService chat = chat();

        chat.send(alice, "default", "look [ITEM] and [item] here", null);
        String line = lastLineFor(chat, bob);
        assertTrue(plain(line).endsWith("look [Excalibur] and [item] here"), "only the first token is replaced: " + plain(line));
        assertTrue(line.contains("\"color\":\"aqua\",\"text\":\"Excalibur\""), "the name keeps its own colour: " + line);
        for (String part : List.of("enchantment.minecraft.sharpness", "enchantment.level.5", "enchantment.minecraft.mending",
                "item.durability", "\"1500\"", "\"1561\"", "Forged in ", "\"show_text\"")) {
            assertTrue(line.contains(part), part + " in the tooltip: " + line);
        }
        assertFalse(line.contains("enchantment.level.1"), "a one-level enchantment shows no level");
        assertTrue(console.stream().anyMatch(l -> l.contains("Alice: look [Excalibur] and [item] here")), "the console reads the name: " + console);
        chat.close();
    }

    @Test
    void anUnnamedStackUsesItsTypeAndAmountAndTheOffHandCounts() throws Exception {
        ItemStack held = sword(null, 3, 0, List.of());
        when(inventory.getItemInOffHand()).thenReturn(held);
        ChatService chat = chat();

        chat.send(alice, "default", "got [i]!", null);
        String line = lastLineFor(chat, bob);
        assertTrue(plain(line).endsWith("got [Diamond Sword x3]!"), plain(line));
        assertFalse(line.contains("item.durability"), "an undamaged item shows no durability");
        chat.close();
    }

    @Test
    void aNameCannotFormatTheLineAndALongOneIsCut() throws Exception {
        ItemStack held = sword("&cRed <rainbow>Name\nSecond line that goes on and on and on", 1, 0, List.of());
        when(inventory.getItemInMainHand()).thenReturn(held);
        ChatService chat = chat();

        chat.send(alice, "default", "[item]", null);
        String text = plain(lastLineFor(chat, bob));
        assertTrue(text.endsWith("[&cRed <rainbow>NameSecond line that goe…]"), text);
        chat.close();
    }

    @Test
    void withoutThePermissionAnEmptyHandOrWhileCoolingDownTheTokenStays() throws Exception {
        config.set("chat.item.cooldown-seconds", 30);
        ChatService chat = chat();

        chat.send(alice, "default", "empty [item]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("empty [item]"));

        ItemStack held = sword(null, 1, 0, List.of());
        when(inventory.getItemInMainHand()).thenReturn(held);
        alicePerms.remove(ChatItemSettings.PERMISSION);
        chat.send(alice, "default", "denied [item]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("denied [item]"));

        alicePerms.add(ChatItemSettings.PERMISSION);
        chat.send(alice, "default", "first [item]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("first [Diamond Sword]"));
        clock.addAndGet(12_000);
        chat.send(alice, "default", "second [item]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("second [item]"), "the message still goes out");
        verify(messages).send(eq(alice), eq(Messages.CHAT_ITEM_COOLDOWN), eq("{time}"), eq("18"));

        alicePerms.add(ChatItemSettings.BYPASS);
        chat.send(alice, "default", "third [item]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("third [Diamond Sword]"));
        verify(messages, times(1)).send(eq(alice), eq(Messages.CHAT_ITEM_COOLDOWN), any(String[].class));
        chat.close();
    }

    @Test
    void theShippedSettingsAndBadValues() throws Exception {
        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("modules/chat.yml")) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        List<String> warnings = new ArrayList<>();
        assertEquals(new ChatItemSettings(true, List.of("[item]", "[i]"), ChatItemSettings.DEFAULT_FORMAT, 0, 40),
                ChatItemSettings.read(shipped, warnings::add));
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));

        YamlConfiguration odd = new YamlConfiguration();
        odd.set("chat.item.tokens", List.of("[HAND]", "has space", "@me", "[hand]"));
        odd.set("chat.item.format", "&7[no item]");
        odd.set("chat.item.cooldown-seconds", -3);
        odd.set("chat.item.max-name-length", 500);
        ChatItemSettings read = ChatItemSettings.read(odd, warnings::add);
        assertEquals(List.of("[hand]"), read.tokens());
        assertEquals(ChatItemSettings.DEFAULT_FORMAT, read.format());
        assertEquals(0, read.cooldownMillis());
        assertEquals(64, read.maxNameLength());
        assertEquals(3, warnings.size(), String.join(" | ", warnings));
    }

    @Test
    void theFormatWrapsTheNameAndTheMessageColourStaysOutside() throws Exception {
        config.set("chat.item.format", "&e<{item}>{amount}");
        ItemStack held = sword(null, 2, 0, List.of());
        when(inventory.getItemInMainHand()).thenReturn(held);
        ChatService chat = chat();
        chat.send(alice, "default", "a [item] b", null);
        String line = lastLineFor(chat, bob);
        assertTrue(plain(line).endsWith("a <Diamond Sword> x2 b"), plain(line));
        assertEquals("yellow", colourOf(line, "<Diamond Sword> x2"), "an unstyled name takes the format's colour: " + line);
        assertEquals("white", colourOf(line, " b"), "the message after it keeps its own");
        verify(messages, never()).send(eq(alice), eq(Messages.CHAT_ITEM_COOLDOWN), any(String[].class));
        chat.close();
    }
    private void tokens() {
        config.set("chat.tokens.ping.match", List.of("[ping]"));
        config.set("chat.tokens.ping.text", "&7[&f%allium_ping%ms&7]");
        config.set("chat.tokens.pos.match", List.of("[pos]", "[loc]"));
        config.set("chat.tokens.pos.text", "&7[&f%allium_x%, %allium_y%, %allium_z%&7]");
        config.set("chat.tokens.pos.hover", List.of("&7World: &f%allium_world%", "&7Shared by you"));
        alicePerms.add("allium.chat.token.ping");
        alicePerms.add("allium.chat.token.pos");
    }

    @Test
    void tokensBecomeTheWritersPlaceholdersOncePerMessage() throws Exception {
        tokens();
        ChatService chat = chat();

        chat.send(alice, "default", "lag [PING] at [loc], again [ping] [pos]", null);
        String line = lastLineFor(chat, bob);
        assertTrue(plain(line).endsWith("lag [42ms] at [1, 64, -3], again [ping] [pos]"),
                "the first of each token is replaced, by any of its matches: " + plain(line));
        assertEquals("white", colourOf(line, "42ms"));
        assertEquals("World: world_nether\nShared by you", hoverOf(line, "1, 64, -3"), "the hover, line by line: " + line);
        assertEquals(null, hoverOf(line, "42ms"), "a token without a hover has none");
        assertTrue(console.stream().anyMatch(l -> l.contains("Alice: lag [42ms] at [1, 64, -3], again [ping] [pos]")), console.toString());

        config.set("chat.tokens.money.match", List.of("[bal]"));
        config.set("chat.tokens.money.text", "&7[&f%allium_balance_display%&7] %unknown_one%");
        alicePerms.add("allium.chat.token.money");
        chat.reload();
        chat.send(alice, "default", "broke [bal]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("broke [bal]"), "a placeholder without a value leaves the token as written: "
                + plain(lastLineFor(chat, bob)));
        when(placeholders.request(eq(alice), eq("balance_display"))).thenReturn("$5");
        chat.send(alice, "default", "rich [bal]", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("rich [$5] %unknown_one%"), "an unknown one stays as written: "
                + plain(lastLineFor(chat, bob)));

        alicePerms.remove("allium.chat.token.ping");
        var context = mock(codes.castled.allium.command.BukkitCommandContext.class);
        when(context.sender()).thenReturn(alice);
        when(context.label()).thenReturn("me");
        when(context.args()).thenReturn(new String[]{"checks", "[ping]", "[pos]"});
        when(context.spec()).thenReturn(codes.castled.allium.command.spec.CoreCommandSpecs.CHAT_SPECS.stream()
                .filter(spec -> spec.canonicalName().equals("action")).findFirst().orElseThrow());
        chat.dispatch(context);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("checks [ping] [1, 64, -3]"), "/me too, and only with the permission: "
                + plain(lastLineFor(chat, bob)));
        chat.close();
    }

    @Test
    void anItemAndTokensInOneMessageEachKeepTheirOwnHover() throws Exception {
        tokens();
        ItemStack held = sword("§bExcalibur", 1, 0, List.of());
        when(inventory.getItemInMainHand()).thenReturn(held);
        when(placeholders.request(eq(alice), eq("ping"))).thenReturn("§k&l<red>" + "9".repeat(150) + "\n");
        ChatService chat = chat();

        chat.send(alice, "default", "[pos][item] [ping]", null);
        String line = lastLineFor(chat, bob);
        String text = plain(line);
        assertTrue(text.contains("[1, 64, -3][Excalibur] ["), text);
        assertTrue(hoverOf(line, "Excalibur").contains("Excalibur"), "the item keeps its tooltip: " + line);
        assertTrue(hoverOf(line, "1, 64, -3").startsWith("World: "), "the position keeps its own: " + line);
        String ping = text.substring(text.indexOf("] [") + 2);
        assertEquals(ChatTokenSettings.MAX_GLYPHS, ping.codePointCount(0, ping.length()), "a long value is cut: " + ping);
        assertTrue(ping.endsWith("…"), ping);
        assertFalse(ping.contains("\n"), "a value stays on one line");
        chat.close();
    }

    @Test
    void theShippedTokensAndBadOnes() throws Exception {
        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("modules/chat.yml")) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        List<String> warnings = new ArrayList<>();
        ChatTokenSettings read = ChatTokenSettings.read(shipped, warnings::add);
        assertEquals(List.of("ping", "pos", "money", "playtime"), read.tokens().stream().map(ChatTokenSettings.Token::name).toList());
        assertEquals(List.of("[pos]", "[loc]"), read.tokens().get(1).match());
        assertEquals("allium.chat.token.playtime", read.tokens().get(3).permission());
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));

        YamlConfiguration odd = new YamlConfiguration();
        odd.set("chat.tokens.has space.text", "x");
        odd.set("chat.tokens.Coords.text", "&7%allium_x%");
        odd.set("chat.tokens.empty.text", " ");
        odd.set("chat.tokens.off.text", "x");
        odd.set("chat.tokens.off.enabled", false);
        odd.set("chat.tokens.twice.match", List.of("[COORDS]", "@at", "[here]"));
        odd.set("chat.tokens.twice.text", "y");
        odd.set("chat.tokens.flat", "not a section");
        read = ChatTokenSettings.read(odd, warnings::add);
        assertEquals(List.of("Coords", "twice"), read.tokens().stream().map(ChatTokenSettings.Token::name).toList());
        assertEquals(List.of("[coords]"), read.tokens().get(0).match(), "without match, [<name>]");
        assertEquals("allium.chat.token.coords", read.tokens().get(0).permission());
        assertEquals(List.of("[here]"), read.tokens().get(1).match());
        assertEquals(5, warnings.size(), String.join(" | ", warnings));
    }
    @Test
    void invAndEnderShareACopyThatOthersOpenReadOnly() throws Exception {
        windows();
        alicePerms.add(ChatSnapshotSettings.INVENTORY_PERMISSION);
        alicePerms.add(ChatSnapshotSettings.ENDER_PERMISSION);
        ItemStack sword = sword("§bExcalibur", 1, 0, List.of());
        when(inventory.getItem(anyInt())).thenAnswer(call -> call.<Integer>getArgument(0) == 2 ? sword : null);
        when(inventory.getHeldItemSlot()).thenReturn(2);
        org.bukkit.inventory.Inventory ender = mock(org.bukkit.inventory.Inventory.class);
        ItemStack pearl = sword(null, 16, 0, List.of());
        ItemStack[] enderItems = new ItemStack[27];
        enderItems[5] = pearl;
        when(ender.getContents()).thenReturn(enderItems);
        when(alice.getEnderChest()).thenReturn(ender);
        config.set("chat.inventory.enabled", true);
        ChatService chat = chat();

        chat.send(alice, "default", "look [INV] and [ec] and [inv]", null);
        String line = lastLineFor(chat, bob);
        assertTrue(plain(line).endsWith("look [Alice's Inventory] and [Alice's Ender Chest] and [inv]"), plain(line));
        assertEquals("Click to look inside", hoverOf(line, "Alice's Inventory"));
        String id = viewId(line);
        assertTrue(id != null && id.matches("[a-z2-9]{10}"), line);

        // The copy is the inventory as it was: changing it afterwards changes nothing.
        when(inventory.getItem(anyInt())).thenReturn(null);
        view(chat, bob, id);
        verify(bob).openInventory(any(org.bukkit.inventory.Inventory.class));
        assertEquals("Alice's Inventory", titles.get(0));
        assertTrue(holders.get(0) instanceof ChatSnapshots.View);
        assertEquals(sword, windows.get(0).get(codes.castled.allium.moderation.InspectionLayout.MAIN_HAND_GUI_SLOT),
                () -> "the held item is in the main-hand cell: " + windows.get(0).keySet());

        // Nothing can be taken or put in.
        var click = mock(org.bukkit.event.inventory.InventoryClickEvent.class);
        var clickView = mock(org.bukkit.inventory.InventoryView.class);
        org.bukkit.inventory.Inventory top = mock(org.bukkit.inventory.Inventory.class);
        when(top.getHolder()).thenReturn(holders.get(0));
        when(clickView.getTopInventory()).thenReturn(top);
        when(click.getView()).thenReturn(clickView);
        new ChatSnapshots().onClick(click);
        verify(click).setCancelled(true);

        String enderLine = line.substring(line.indexOf("Ender Chest") - 30);
        String enderId = null;
        List<BaseComponent> all = new ArrayList<>(List.of(ComponentSerializer.parse(line)));
        for (int i = 0; i < all.size(); i++) {
            BaseComponent node = all.get(i);
            if (node.getExtra() != null) all.addAll(node.getExtra());
            if (node instanceof net.md_5.bungee.api.chat.TextComponent t && t.getText().contains("Ender Chest") && node.getClickEvent() != null) {
                enderId = node.getClickEvent().getValue().substring("/chatview ".length());
            }
        }
        assertFalse(id.equals(enderId), enderLine);
        view(chat, bob, enderId);
        assertEquals("Alice's Ender Chest", titles.get(1));
        assertEquals(pearl, windows.get(1).get(5));

        // Gone after keep-minutes, or never there.
        clock.addAndGet(16 * 60_000L);
        view(chat, bob, id);
        view(chat, bob, "nosuchid00");
        verify(messages, times(2)).send(eq(bob), eq(Messages.CHAT_SNAPSHOT_GONE));
        assertEquals(2, windows.size());
        chat.close();
    }

    @Test
    void withoutThePermissionInvStaysAndTheShippedSettingsRead() throws Exception {
        ChatService chat = chat();
        alicePerms.remove(ChatSnapshotSettings.INVENTORY_PERMISSION);
        chat.send(alice, "default", "no [inv] here", null);
        assertTrue(plain(lastLineFor(chat, bob)).endsWith("no [inv] here"));
        chat.close();

        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("modules/chat.yml")) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        List<String> warnings = new ArrayList<>();
        ChatSnapshotSettings read = ChatSnapshotSettings.read(shipped, warnings::add);
        assertEquals(new ChatSnapshotSettings(true, List.of("[inv]", "[inventory]"), List.of("[ender]", "[enderchest]", "[ec]"),
                ChatSnapshotSettings.DEFAULT_INVENTORY_FORMAT, ChatSnapshotSettings.DEFAULT_ENDER_FORMAT, ChatSnapshotSettings.DEFAULT_HOVER,
                15 * 60_000L), read);
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));

        YamlConfiguration odd = new YamlConfiguration();
        odd.set("chat.inventory.inventory-tokens", List.of("[bag]", "my bag"));
        odd.set("chat.inventory.ender-tokens", List.of("[BAG]", "[chest]"));
        odd.set("chat.inventory.inventory-format", "");
        odd.set("chat.inventory.keep-minutes", 0);
        read = ChatSnapshotSettings.read(odd, warnings::add);
        assertEquals(List.of("[bag]"), read.inventoryTokens());
        assertEquals(List.of("[chest]"), read.enderTokens());
        assertEquals(ChatSnapshotSettings.DEFAULT_INVENTORY_FORMAT, read.inventoryFormat());
        assertEquals(60_000L, read.keepMillis());
        assertEquals(3, warnings.size(), String.join(" | ", warnings));
    }
}
