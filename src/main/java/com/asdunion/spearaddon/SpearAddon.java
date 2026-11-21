package com.asdunion.spearaddon;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;

/**
 * Separate Meteor entrypoint so the Spear module can be added without touching
 * the main addon class (which other agents may be editing).
 */
public class SpearAddon extends MeteorAddon {
    public static final Category CATEGORY = new Category("AsdUnion's Spear");

    @Override
    public void onInitialize() {
        Modules.get().add(new Spear());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.asdunion.spearaddon";
    }
}
