package com.earth2me.essentials.economy;

import codes.castled.ServerManager.plugins.ServiceReseatTest;

/** Loaded twice to model a provider stranded in a retired plugin classloader. */
public class ReloadedBalance implements ServiceReseatTest.Balance {
    public int balance() { return 17; }
}
