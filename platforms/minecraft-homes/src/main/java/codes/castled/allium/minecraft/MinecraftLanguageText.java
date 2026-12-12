package codes.castled.allium.minecraft;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Renders the legacy and RGB codes emitted by native language templates as vanilla text. */
final class MinecraftLanguageText {
    private static final Pattern COLORS = Pattern.compile("(?i)§x((?:§[0-9a-f]){6})|§([0-9a-fk-or])");

    private MinecraftLanguageText() {}

    static MutableComponent component(String text) {
        if (text.indexOf('§') < 0) return Component.literal(text);
        MutableComponent result = Component.literal("");
        Style style = Style.EMPTY;
        Matcher codes = COLORS.matcher(text);
        int start = 0;
        while (codes.find()) {
            if (codes.start() > start) result.append(Component.literal(text.substring(start, codes.start())).setStyle(style));
            String rgb = codes.group(1);
            if (rgb == null) {
                style = style.applyLegacyFormat(ChatFormatting.getByCode(codes.group(2).charAt(0)));
            } else {
                style = Style.EMPTY.withColor(Integer.parseInt(rgb.replace("§", ""), 16));
            }
            start = codes.end();
        }
        if (start < text.length()) result.append(Component.literal(text.substring(start)).setStyle(style));
        return result;
    }
}
