package com.asdunion.test;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerData;

/** Connects the CI client to the in-workflow server once the title screen is up. */
public class TotemTestClient implements ClientModInitializer {
    private boolean tried;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient mc) {
        if (tried || System.getenv("ASD_CONNECT_TEST") == null) return;
        if (mc.world != null || mc.player != null) return;
        tried = true;
        mc.execute(() -> ConnectScreen.startConnecting(
            new TitleScreen(),
            mc,
            ServerAddress.parseString("127.0.0.1:25565"),
            new ServerData("CI", "127.0.0.1:25565", ServerData.Type.OTHER),
            false,
            null
        ));
    }
}
