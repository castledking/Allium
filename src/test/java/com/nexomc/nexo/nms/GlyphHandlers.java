package com.nexomc.nexo.nms;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;

import java.util.Locale;

/** Models Nexo's replacement API because the published compile-only jar has no method bodies. */
public final class GlyphHandlers {
    private GlyphHandlers() {}

    public static Component transformGlyphs(Component text, Locale locale) {
        return text.replaceText(config -> config.match("(?<!\\\\)<(?:glyph|g):catwhite>|(?<!\\\\):catwhite:")
                .replacement(Component.text("\ue001").font(Key.key("nexo:default"))));
    }
}
