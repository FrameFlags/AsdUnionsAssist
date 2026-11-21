package com.asdunion.spearaddon;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;

/**
 * Separate Meteor entrypoint for the Spear module. It uses AsdUnionsAssist's
 * existing category instead of registering a second one.
 */
public class SpearAddon extends MeteorAddon {
    @Override
    public void onInitialize() {
        Modules.get().add(new Spear());
    }

    @Override
    public String getPackage() {
        return "com.asdunion.spearaddon";
    }
}
