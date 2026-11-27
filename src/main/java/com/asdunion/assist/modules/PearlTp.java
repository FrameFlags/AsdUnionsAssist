package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.Hand;

/**
 * Silently looks straight up, throws an ender pearl and then a wind charge at
 * the same angle. The wind charge catches the pearl and blasts the player up.
 */
public class PearlTp extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> keybind = sgGeneral.add(new KeybindSetting.Builder()
        .name("keybind")
        .description("Manually trigger the pearl + wind charge teleport.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Boolean> restoreView = sgGeneral.add(new BoolSetting.Builder()
        .name("restore-view")
        .description("Restore your original yaw/pitch after throwing.")
        .defaultValue(true)
        .build()
    );

    private static PearlTp instance;

    private int triggerCooldown;
    private boolean keyWasPressed;

    public PearlTp() {
        super(AsdUnionsAssist.CATEGORY, "pearl-tp",
            "Look straight up, throw a pearl, then hit it with a wind charge to teleport upward.");
        instance = this;
    }

    @Override
    public void onDeactivate() {
        triggerCooldown = 0;
    }

    /** Called by the auto-detect module (and by the keybind). */
    public static void trigger() {
        if (instance != null && instance.isActive()) instance.fire();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (triggerCooldown > 0) triggerCooldown--;
        boolean pressed = keybind.get().isPressed();
        if (pressed && !keyWasPressed) fire();
        keyWasPressed = pressed;
    }

    private void fire() {
        if (triggerCooldown > 0 || mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (!InvUtils.findInHotbar(Items.ENDER_PEARL).found()) return;
        if (!InvUtils.findInHotbar(Items.WIND_CHARGE).found()) return;

        triggerCooldown = 30;

        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        float yaw = oldYaw;
        float pitch = -90.0f; // straight up

        // Silent rotation: the server sees the look packet, our own view is
        // restored right after both projectiles are thrown.
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
            yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));

        throwItem(Items.ENDER_PEARL);
        throwItem(Items.WIND_CHARGE);

        if (restoreView.get()) {
            mc.player.setYaw(oldYaw);
            mc.player.setPitch(oldPitch);
        }
    }

    private void throwItem(Item item) {
        var found = InvUtils.findInHotbar(item);
        if (!found.found()) return;

        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(found.slot(), false)) return;
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        InvUtils.swap(previous, false);
    }
}
