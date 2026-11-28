package com.asdunion.test;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;

/** Connects the CI client to the in-workflow server once the title screen is up. */
public class TotemTestClient implements ClientModInitializer {
    private boolean tried;

    @Override
    public void onInitializeClient() {
        System.out.println("[TOTEM-TEST-CLIENT] init, ASD_CONNECT_TEST=" + (System.getenv("ASD_CONNECT_TEST") != null));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient mc) {
        if (tried || System.getenv("ASD_CONNECT_TEST") == null) return;
        if (mc.world != null || mc.player != null) return;
        tried = true;
        System.out.println("[TOTEM-TEST-CLIENT] connecting to CI server");
        mc.execute(() -> ConnectScreen.connect(
            new TitleScreen(),
            mc,
            ServerAddress.parse("127.0.0.1:25565"),
            new ServerInfo("CI", "127.0.0.1:25565", ServerInfo.ServerType.OTHER),
            false,
            null
        ));
    }
}
