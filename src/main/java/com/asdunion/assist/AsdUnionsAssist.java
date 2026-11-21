package com.asdunion.assist;

import com.asdunion.assist.modules.Mace;
import com.asdunion.assist.modules.Sprint;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class AsdUnionsAssist extends MeteorAddon {
    public static final Category CATEGORY = new Category("AsdUnion's Assist");

    @Override
    public void onInitialize() {
        Modules.get().add(new Mace());
        Modules.get().add(new Sprint());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.asdunion.assist";
    }
}
