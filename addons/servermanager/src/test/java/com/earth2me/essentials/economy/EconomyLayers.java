package com.earth2me.essentials.economy;

/** Matches Essentials' static registry boundary, which is not a plugin field. */
public final class EconomyLayers {
    public static Object selectedLayer;
    public static Object getSelectedLayer() { return selectedLayer; }
}
