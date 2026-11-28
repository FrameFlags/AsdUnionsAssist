package com.asdunion.test;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Server-side harness: forces real totem pops and records whether the client refills the offhand. */
public class TotemTestMod implements DedicatedServerModInitializer {
    private static final String PLAYER = "AsdTestBot";
    private static final int TARGET_POPS = 3;

    private int ticks;
    private int pops;
    private int refills;
    private int lastCount;
    private int popTick = -1;
    private boolean setup;
    private boolean finished;

    @Override
    public void onInitializeServer() {
        log("server harness initialized");
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
    }

    private void tick(MinecraftServer server) {
        if (finished) return;
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(PLAYER);
        if (ticks % 200 == 0) log("tick " + ticks + " player=" + (player != null));
        if (player == null) return;

        if (!setup) {
            player.getInventory().insertStack(new ItemStack(Items.TOTEM_OF_UNDYING, 6));
            player.equipStack(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            setup = true;
            lastCount = count(player);
            log("setup: totems=" + lastCount + " offhand=" + offhand(player));
            return;
        }

        ticks++;
        int count = count(player);
        if (count < lastCount) {
            pops++;
            popTick = ticks;
            log("POP " + pops + ": totems=" + count + " offhand=" + offhand(player));
        }
        lastCount = count;

        if (popTick > 0 && offhand(player)) {
            refills++;
            popTick = -1;
            log("REFILL " + refills + " confirmed server-side");
        }

        if (pops < TARGET_POPS && ticks % 50 == 0 && popTick < 0) {
            player.damage((ServerWorld) player.getEntityWorld(), player.getDamageSources().generic(), 1000.0f);
        }

        if (pops >= TARGET_POPS || ticks > 1800) {
            boolean pass = pops >= TARGET_POPS && refills >= TARGET_POPS;
            log("RESULT " + (pass ? "PASS" : "FAIL") + " pops=" + pops + " refills=" + refills);
            finished = true;
        }
    }

    private static boolean offhand(ServerPlayerEntity player) {
        return player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING);
    }

    private static int count(ServerPlayerEntity player) {
        int total = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            if (inv.getStack(i).isOf(Items.TOTEM_OF_UNDYING)) total += inv.getStack(i).getCount();
        }
        if (offhand(player)) total += player.getOffHandStack().getCount();
        return total;
    }

    private void log(String message) {
        String line = "[TOTEM-TEST] " + message;
        System.out.println(line);
        try {
            String file = System.getenv().getOrDefault("TOTEM_RESULT_FILE", "/tmp/totem-results.txt");
            Files.writeString(Path.of(file), line + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }
}
