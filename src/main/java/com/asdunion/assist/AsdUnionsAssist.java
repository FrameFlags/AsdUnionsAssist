package com.asdunion.assist;

import com.asdunion.assist.modules.AddFriend;
import com.asdunion.assist.modules.AutoLegitTotem;
import com.asdunion.assist.modules.AutoTotem;
import com.asdunion.assist.modules.FastXp;
import com.asdunion.assist.modules.LocatorPlayerCoordinateCalculator;
import com.asdunion.assist.modules.Mace;
import com.asdunion.assist.modules.PearlTp;
import com.asdunion.assist.modules.AutoPearlTp;
import com.asdunion.assist.modules.PearlDrop;
import com.asdunion.assist.modules.AutoCart;
import com.asdunion.assist.modules.AntiServerCheck;
import com.asdunion.assist.modules.PerfectWindchargeBoost;
import com.asdunion.assist.modules.Sprint;
import com.asdunion.assist.commands.LocateCommand;
import com.asdunion.assist.utils.FriendManager;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class AsdUnionsAssist extends MeteorAddon {
    public static final Category CATEGORY = new Category("AsdUnion's Assist");

    @Override
    public void onInitialize() {
        System.out.println("[ASD-TEST] addon initialized");
        Modules.get().add(new AntiServerCheck());
        Modules.get().add(new Mace());
        Modules.get().add(new PearlTp());
        Modules.get().add(new AutoPearlTp());
        Modules.get().add(new PearlDrop());
        Modules.get().add(new AutoCart());
        Modules.get().add(new Sprint());
        Modules.get().add(new AutoLegitTotem());
        Modules.get().add(new AutoTotem());
        Modules.get().add(new FastXp());
        Modules.get().add(new LocatorPlayerCoordinateCalculator());
        Modules.get().add(new PerfectWindchargeBoost());
        Modules.get().add(new AddFriend());
        MeteorClient.EVENT_BUS.subscribe(FriendManager.INSTANCE);
        Commands.add(new LocateCommand());
        if (System.getenv("ASD_TOTEM_TEST") != null) {
            Modules.get().get(AutoTotem.class).toggle();
            System.out.println("[ASD-TEST] AutoTotem force-enabled for CI");
        }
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
