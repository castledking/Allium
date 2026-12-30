package codes.castled.allium.discord.bridge;

import codes.castled.allium.pack.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Outbound-only delivery for servers without a Discord bot. Called on the relay worker. */
final class DiscordWebhook {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    void send(URI uri, DiscordPayload payload) throws IOException, InterruptedException {
        String boundary = "allium" + UUID.randomUUID();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(12))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body(payload, boundary))).build();
        for (int attempt = 0; attempt < 2; attempt++) {
            var response = http.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 == 2) return;
            if (response.statusCode() != 429 || attempt > 0) throw new IOException("Webhook status " + response.statusCode());
            long delay = response.headers().firstValueAsLong("Retry-After").orElse(1);
            if (delay < 0 || delay > 10) throw new IOException("Discord rate limit");
            Thread.sleep(Math.max(1, delay) * 1000L);
        }
    }

    static byte[] body(DiscordPayload payload, String boundary) {
        var embeds = new ArrayList<Map<String, Object>>();
        var attachments = new ArrayList<Map<String, Object>>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("title", payload.title());
        first.put("description", payload.text());
        first.put("color", payload.color());
        embeds.add(first);
        for (var image : payload.images()) {
            int index = attachments.size();
            attachments.add(Map.of("id", index, "filename", image.filename(), "description", image.title()));
            var embed = index == 0 ? first : new LinkedHashMap<String, Object>();
            if (index > 0) {
                embed.put("title", image.title());
                embed.put("color", payload.color());
                embeds.add(embed);
            }
            embed.put("image", Map.of("url", "attachment://" + image.filename()));
        }
        String json = Json.write(Map.of("embeds", embeds, "attachments", attachments, "allowed_mentions", Map.of("parse", List.of())));
        var bytes = new ByteArrayOutputStream();
        String header = "--" + boundary + "\r\nContent-Disposition: form-data; name=";
        bytes.writeBytes((header + "\"payload_json\"\r\nContent-Type: application/json\r\n\r\n" + json + "\r\n").getBytes(StandardCharsets.UTF_8));
        int index = 0;
        for (var image : payload.images()) {
            bytes.writeBytes((header + "\"files[" + index++ + "]\"; filename=\"" + image.filename()
                    + "\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            bytes.writeBytes(image.bytes());
            bytes.writeBytes(new byte[]{13, 10});
        }
        bytes.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return bytes.toByteArray();
    }
}
