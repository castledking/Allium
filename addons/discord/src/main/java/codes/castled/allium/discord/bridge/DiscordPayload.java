package codes.castled.allium.discord.bridge;

import java.util.List;

record DiscordPayload(String title, String text, int color, List<Image> images, boolean privateReply) {
    static final int LILAC = 0xb899ff, MINT = 0x5ed5ae;
    record Image(String filename, byte[] bytes, String title) {}

    DiscordPayload {
        title = limit(title, 240);
        text = limit(text, 3000);
        images = List.copyOf(images);
    }

    static DiscordPayload notice(String text) {
        return new DiscordPayload("Allium", text, LILAC, List.of(), true);
    }

    static String limit(String input, int max) {
        if (input == null) return "";
        String clean = input.replaceAll("(?i)§[0-9a-fk-orx]", "").replaceAll("[\\p{Cntrl}&&[^\\n]]", "").strip();
        if (clean.length() <= max) return clean;
        int end = max - 1;
        return clean.substring(0, Character.isHighSurrogate(clean.charAt(end-1)) ? end-1 : end) + "…";
    }
}
