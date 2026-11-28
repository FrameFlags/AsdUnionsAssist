package com.asdunion.test;

import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.settings.Setting;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;

/**
 * Drives a real client under Xvfb into the in-workflow server. It does not implement any
 * combat logic: it switches on the add-on's real "mace" module and calls the same vanilla
 * attack/glide APIs a player would, so Meteor's own event handlers do the work.
 */
public final class CombatTestClient implements ClientModInitializer {
    private boolean tried;
    private boolean configured;
    private Module mace;
    private ArmorStandEntity target;
    private int ticks;

    @Override
    public void onInitializeClient() {
        log("init ASD_COMBAT_TEST=" + (System.getenv("ASD_COMBAT_TEST") != null)
            + " ASD_CONNECT_TEST=" + (System.getenv("ASD_CONNECT_TEST") != null));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient mc) {
        if (System.getenv("ASD_CONNECT_TEST") == null) return;

        if (!tried && mc.world == null && mc.player == null) {
            tried = true;
            log("connecting to 127.0.0.1:25565");
            mc.execute(() -> ConnectScreen.connect(
                new TitleScreen(),
                mc,
                ServerAddress.parse("127.0.0.1:25565"),
                new ServerInfo("CI", "127.0.0.1:25565", ServerInfo.ServerType.OTHER),
                false,
                null
            ));
            return;
        }
        if (mc.player == null || mc.world == null) return;

        ticks++;
        if (!configured) configureMace();
        target = findTarget(mc);
        aimGradually(mc);

        // Retries inside each phase window absorb client/server tick drift under Xvfb.
        // They are at least 6 ticks apart, so they cannot trip the <2 tick attack check.
        if (ticks == 100 || ticks == 110 || ticks == 120) attack(mc, "breach");
        if (ticks == 258 || ticks == 264 || ticks == 270) attack(mc, "slam");
        if (ticks == 426) startGlide(mc);
        if (ticks == 428) fireRocket(mc);
        if (ticks == 445 || ticks == 455 || ticks == 465) attack(mc, "elytra");

        if (ticks % 50 == 0) {
            log("tick=" + ticks + " target=" + (target != null)
                + " mace=" + (mace != null && mace.isActive())
                + " pos=" + mc.player.getX() + "," + mc.player.getY() + "," + mc.player.getZ() + " ground=" + mc.player.isOnGround()
                + " gliding=" + mc.player.isGliding());
        }
    }

    /** Test-only configuration of the real module; gameplay source is untouched. */
    private void configureMace() {
        mace = Modules.get().get("mace");
        if (mace == null) {
            log("ERROR: Meteor module 'mace' not found (add-on/Meteor did not load)");
            configured = true;
            return;
        }
        // ArmorStand is MISC and is not in the module's default entity set, so add it explicitly.
        set("entities", "minecraft:armor_stand,minecraft:player,minecraft:zombie,minecraft:villager");
        set("breach-on-ground", "true");
        set("fall-spam", "true");
        // Isolate the three mace paths from the spear double-pop path.
        set("double-pop", "false");
        // Keep scripted slams inside the server's 3.7 block reach check.
        set("double-pop-range", "3.5");
        set("dive-speed", "3.0");
        set("elytra-crosshair-only", "false");
        if (!mace.isActive()) mace.toggle();
        log("MACE configured active=" + mace.isActive());
        configured = true;
    }

    private void set(String name, String value) {
        Setting<?> setting = mace.settings.get(name);
        if (setting == null) {
            log("ERROR: mace setting '" + name + "' not found");
            return;
        }
        log("setting " + name + "=" + value + " ok=" + setting.parse(value));
    }

    private ArmorStandEntity findTarget(MinecraftClient mc) {
        Box box = new Box(mc.player.getX() - 32, mc.player.getY() - 32, mc.player.getZ() - 32,
            mc.player.getX() + 32, mc.player.getY() + 32, mc.player.getZ() + 32);
        for (Entity entity : mc.world.getOtherEntities(mc.player, box, e -> e instanceof ArmorStandEntity)) {
            return (ArmorStandEntity) entity;
        }
        return null;
    }

    /** Turn at most 4 degrees per tick so the server never samples a >75 degree snap. */
    private void aimGradually(MinecraftClient mc) {
        if (target == null || !target.isAlive()) return;
        float wantedYaw = (float) Rotations.getYaw(target);
        float wantedPitch = (float) Rotations.getPitch(target, Target.Body);
        float yaw = mc.player.getYaw() + MathHelper.clamp(
            MathHelper.wrapDegrees(wantedYaw - mc.player.getYaw()), -4.0f, 4.0f);
        float pitch = mc.player.getPitch() + MathHelper.clamp(
            wantedPitch - mc.player.getPitch(), -4.0f, 4.0f);
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
            yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));
    }

    /** Vanilla attack path: Meteor's AttackEntityEvent handler runs from this call. */
    private void attack(MinecraftClient mc, String label) {
        if (target == null || !target.isAlive() || mc.interactionManager == null) {
            log("ATTACK skipped " + label + " (no target)");
            return;
        }
        mc.interactionManager.attackEntity(mc.player, target);
        mc.player.swingHand(Hand.MAIN_HAND);
        log("ATTACK " + label + " tick=" + ticks + " dist=" + mc.player.distanceTo(target));
    }

    /** startGliding() only sets the client flag; the packet is what the server validates. */
    private void startGlide(MinecraftClient mc) {
        mc.player.startGliding();
        mc.player.networkHandler.sendPacket(new ClientCommandC2SPacket(
            mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        log("GLIDE start tick=" + ticks + " chest=" + mc.player.getEquippedStack(
            net.minecraft.entity.EquipmentSlot.CHEST).getItem());
    }

    private void fireRocket(MinecraftClient mc) {
        int slot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.isOf(Items.FIREWORK_ROCKET)) {
                slot = i;
                break;
            }
        }
        if (slot == -1) {
            log("ERROR: no firework rocket in hotbar");
            return;
        }
        InvUtils.swap(slot, false);
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        log("ROCKET fired tick=" + ticks + " slot=" + slot);
    }

    private static void log(String message) {
        System.out.println("[COMBAT-TEST-CLIENT] " + message);
    }
}
