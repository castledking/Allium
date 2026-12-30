package codes.castled.allium.discord.bridge;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageType;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.events.session.ShutdownEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The bot talks to a single configured guild and text channel. No game objects cross this boundary. */
final class DiscordBot extends ListenerAdapter implements AutoCloseable {
    private static final long COOLDOWN = TimeUnit.SECONDS.toNanos(3);
    private static final String FAILED = "The server couldn't complete that request. Please try again.";
    private final DiscordSettings settings;
    private final DiscordService service;
    private final Consumer<String> log;
    private final List<SlashCommandData> slash;
    private final LinkedHashMap<String, Long> cooldowns = new LinkedHashMap<>();
    private volatile JDA client;
    private volatile boolean closed;
    private boolean started;
    private long lastWarning;

    DiscordBot(DiscordSettings settings, DiscordService service, Consumer<String> log) {
        this.settings = settings;
        this.service = service;
        this.log = log;
        this.slash = settings.commands() ? commands(settings.linking()) : List.of();
    }

    /** Called on DiscordService's worker. Never hold the lifecycle lock over JDA login. */
    void start() {
        synchronized (this) {
            if (closed || started || settings.token().isBlank()) return;
            started = true;
        }
        try {
            EnumSet<GatewayIntent> intents = settings.inbound()
                    ? EnumSet.of(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
                    : EnumSet.noneOf(GatewayIntent.class);
            JDA created = JDABuilder.createLight(settings.token(), intents)
                    .setEnableShutdownHook(false).addEventListeners(this).build();
            synchronized (this) {
                if (!closed) {
                    client = created;
                    return;
                }
            }
            created.shutdownNow();
        } catch (RuntimeException | LinkageError unavailable) {
            warn("Discord bot could not start. Check the token, gateway intents and server connectivity.");
        }
    }

    @Override
    public void onReady(ReadyEvent event) {
        if (closed) return;
        Guild guild = event.getJDA().getGuildById(settings.guildId());
        if (guild == null || guild.getTextChannelById(settings.channelId()) == null) {
            warn("Discord bot cannot access the configured guild and text channel.");
            return;
        }
        // Upsert individual guild commands. A bulk command update would remove unrelated commands.
        for (SlashCommandData command : slash) {
            if (closed) return;
            try {
                guild.upsertCommand(command).queue(ok -> {}, failure -> warn("Discord command registration failed."));
            } catch (RuntimeException failure) {
                warn("Discord command registration failed.");
            }
        }
    }

    static List<SlashCommandData> commands(boolean linking) {
        List<SlashCommandData> result = new ArrayList<>();
        result.add(Commands.slash("playerlist", "See who is playing and their ping"));
        result.add(Commands.slash("playerinfo", "View a player's public Minecraft information")
                .addOption(OptionType.STRING, "player", "Minecraft name, or omit for your linked player", false));
        result.add(Commands.slash("resourcepack", "Get the server resource pack"));
        result.add(Commands.slash("item", "Share your linked player's held item"));
        result.add(Commands.slash("inv", "Share your linked player's inventory"));
        result.add(Commands.slash("ender", "Share your linked player's ender chest"));
        result.add(Commands.slash("armor", "Share your linked player's armor"));
        result.add(Commands.slash("offhand", "Share your linked player's offhand item"));
        if (linking) {
            result.add(Commands.slash("link", "Request an in-game code or confirm your Minecraft account")
                    .addOption(OptionType.STRING, "player", "Your online Minecraft name", true)
                    .addOption(OptionType.STRING, "code", "The code sent to you in Minecraft", false));
            result.add(Commands.slash("unlink", "Unlink your Minecraft account"));
        }
        return result;
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (closed || !settings.inbound() || !event.isFromGuild()
                || !settings.guildId().equals(event.getGuild().getId())
                || !settings.channelId().equals(event.getChannel().getId()) || event.isWebhookMessage()
                || event.getAuthor().isBot() || event.getAuthor().isSystem()) return;
        Message message = event.getMessage();
        if (message.getType() != MessageType.DEFAULT && message.getType() != MessageType.INLINE_REPLY) return;
        String sender = event.getMember() == null ? event.getAuthor().getEffectiveName() : event.getMember().getEffectiveName();
        String text = message.getContentDisplay();
        if (!text.isBlank()) {
            try { service.incoming(sender, text); }
            catch (RuntimeException failure) { warn("Could not relay a Discord message to the server."); }
        }
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (closed || !settings.commands() || !event.isGuildCommand() || event.getGuild() == null
                || !settings.guildId().equals(event.getGuild().getId()) || event.getUser().isBot()
                || event.getUser().isSystem() || event.isAcknowledged()) return;
        String command = event.getName();
        boolean account = command.equals("link") || command.equals("unlink");
        if (slash.stream().noneMatch(data -> data.getName().equals(command))) return;
        String user = event.getUser().getId();
        try {
            if (!settings.channelId().equals(event.getChannelId())) {
                reject(event, "Use this command in the configured Minecraft channel.");
                return;
            }
            if (!admit(user, System.nanoTime())) {
                reject(event, "Please wait a few seconds before running another command.");
                return;
            }
            String player = event.getOption("player", "", OptionMapping::getAsString);
            String code = event.getOption("code", "", OptionMapping::getAsString);
            // Discord locks visibility at deferral. Keep this original private even on timeout,
            // and post a separate channel message only after a successful public result.
            event.deferReply(true).queue(hook -> execute(hook, user, command, player, code, account),
                    failure -> warn("Discord did not acknowledge a command."));
        } catch (RuntimeException failure) {
            warn("Could not acknowledge a Discord command.");
        }
    }

    private void reject(SlashCommandInteractionEvent event, String reason) {
        event.reply(reason).setEphemeral(true).setAllowedMentions(List.of()).queue(ok -> {}, failure -> {});
    }

    synchronized boolean admit(String user, long now) {
        var entries = cooldowns.entrySet().iterator();
        while (entries.hasNext()) {
            if (now - entries.next().getValue() < COOLDOWN) break;
            entries.remove();
        }
        if (closed || cooldowns.size() >= 4096 || cooldowns.containsKey(user)) return false;
        cooldowns.put(user, now);
        return true;
    }

    private void execute(InteractionHook hook, String user, String command, String player, String code, boolean account) {
        if (closed) return;
        try {
            service.command(user, command, player, code).whenComplete((payload, error) -> {
                if (closed || hook.isExpired()) return;
                if (error != null || payload == null) {
                    privateReply(hook, DiscordPayload.notice(FAILED));
                } else if (account || payload.privateReply()) {
                    privateReply(hook, payload);
                } else {
                    boolean queued = publish(payload, () -> dismiss(hook), () -> privateReply(hook, DiscordPayload.notice(FAILED)));
                    if (!queued) privateReply(hook, DiscordPayload.notice(FAILED));
                }
            });
        } catch (RuntimeException failure) {
            privateReply(hook, DiscordPayload.notice(FAILED));
        }
    }

    private void privateReply(InteractionHook hook, DiscordPayload payload) {
        if (closed || hook.isExpired()) return;
        try {
            hook.editOriginal(MessageEditData.fromCreateData(message(payload))).setAllowedMentions(List.of())
                    .queue(ok -> {}, failure -> warn("Could not deliver a private Discord response."));
        } catch (RuntimeException failure) {
            warn("Could not deliver a private Discord response.");
        }
    }

    private void dismiss(InteractionHook hook) {
        if (closed || hook.isExpired()) return;
        try {
            hook.deleteOriginal().queue(ok -> {}, failure -> {});
        } catch (RuntimeException ignored) { }
    }

    boolean send(DiscordPayload payload) {
        return publish(payload, () -> {}, () -> warn("Discord could not deliver a channel message."));
    }

    private boolean publish(DiscordPayload payload, Runnable delivered, Runnable failed) {
        JDA active = client;
        if (closed || active == null || payload == null || payload.privateReply()) return false;
        try {
            Guild guild = active.getGuildById(settings.guildId());
            TextChannel channel = guild == null ? null : guild.getTextChannelById(settings.channelId());
            if (channel == null || !channel.canTalk()) return false;
            channel.sendMessage(message(payload)).setAllowedMentions(List.of())
                    .queue(ok -> delivered.run(), error -> failed.run());
            return true;
        } catch (RuntimeException failure) {
            warn("Could not send to the configured Discord channel.");
            return false;
        }
    }

    static MessageCreateData message(DiscordPayload payload) {
        MessageCreateBuilder message = new MessageCreateBuilder().setAllowedMentions(List.of()).mentionRepliedUser(false);
        EmbedBuilder embed = new EmbedBuilder().setColor(payload.color());
        if (!payload.title().isBlank()) embed.setTitle(payload.title());
        if (!payload.text().isBlank() && !payload.text().equals(payload.title())) embed.setDescription(payload.text());
        Set<String> used = new HashSet<>();
        for (DiscordPayload.Image image : payload.images()) {
            if (used.size() == Message.MAX_EMBED_COUNT || used.size() == Message.MAX_FILE_AMOUNT) break;
            if (image.bytes() == null || image.bytes().length == 0 || image.bytes().length > Message.MAX_FILE_SIZE) continue;
            String file = image.filename();
            if (file == null || !file.matches("[A-Za-z0-9_-]{1,80}\\.png") || used.contains(file)) {
                int index = used.size();
                do { file = "preview-" + (++index) + ".png"; } while (used.contains(file));
            }
            String label = DiscordPayload.limit(image.title(), 160);
            if (!label.isBlank() && !label.equals(payload.title()) && !label.equals(payload.text())) {
                if (used.isEmpty()) embed.setFooter(label);
                else embed.setTitle(label);
            }
            used.add(file);
            message.addFiles(FileUpload.fromData(image.bytes(), file));
            message.addEmbeds(embed.setImage("attachment://" + file).build());
            embed = new EmbedBuilder().setColor(payload.color());
        }
        if (used.isEmpty()) message.addEmbeds(embed.build());
        return message.build();
    }

    private synchronized void warn(String message) {
        long now = System.nanoTime();
        if (closed || lastWarning != 0 && now - lastWarning < TimeUnit.SECONDS.toNanos(30)) return;
        lastWarning = now;
        // Exceptions can contain webhook URLs, tokens or player-provided arguments.
        log.accept(message);
    }

    @Override
    public void onShutdown(ShutdownEvent event) {
        warn("The Discord connection stopped. Check the token and enabled gateway intents.");
    }

    @Override
    public void close() {
        JDA active;
        synchronized (this) {
            if (closed) return;
            closed = true;
            cooldowns.clear();
            active = client;
            client = null;
        }
        if (active != null) {
            try { active.shutdownNow(); }
            catch (RuntimeException failure) { log.accept("The Discord connection did not shut down cleanly."); }
        }
    }
}
