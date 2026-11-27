package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * Throws an ender pearl straight up, waits, then intercepting-wind-charges it
 * so the blast launches the player upward. Meteor's built-in module bind
 * toggles this module; activating it starts the sequence.
 */
public class PearlTp extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> windDelay = sgGeneral.add(new IntSetting.Builder()
        .name("wind-delay")
        .description("Ticks to wait after the pearl before launching the wind charge.")
        .defaultValue(5)
        .min(1)
        .max(20)
        .sliderRange(1, 15)
        .build()
    );

    private final Setting<Boolean> restoreView = sgGeneral.add(new BoolSetting.Builder()
        .name("restore-view")
        .description("Restore your original yaw/pitch after each throw.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debugLog = sgGeneral.add(new BoolSetting.Builder()
        .name("debug-log")
        .description("Log the pearl/wind intercept calculations.")
        .defaultValue(false)
        .build()
    );

    private static PearlTp instance;

    private boolean pendingFire;
    private boolean sequenceActive;
    private EnderPearlEntity pearl;
    private int highestPearlId;
    private int ticks;
    private boolean awaitingTeleport;
    private int awaitingTicks;
    private double preTeleportY;

    public PearlTp() {
        super(AsdUnionsAssist.CATEGORY, "pearl-tp",
            "Pearl straight up, delayed wind charge intercept, teleport upward.");
        instance = this;
    }

    @Override
    public void onActivate() {
        pendingFire = true;
    }

    @Override
    public void onDeactivate() {
        pendingFire = false;
        sequenceActive = false;
        pearl = null;
        ticks = 0;
        awaitingTeleport = false;
        awaitingTicks = 0;
    }

    /** Called by AutoPearlTp. */
    public static void trigger() {
        if (instance != null && instance.isActive()) instance.pendingFire = true;
    }

    private void debug(String format, Object... args) {
        if (debugLog.get()) MeteorClient.LOG.info("[PearlTp] " + String.format(format, args));
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;
        if (pendingFire) {
            pendingFire = false;
            start();
            return;
        }
        if (awaitingTeleport) {
            awaitingTicks++;
            double rise = mc.player.getY() - preTeleportY;
            if (rise > 3.0 || awaitingTicks > 40) {
                debug("teleport detected (rise=%.2f ticks=%d) - disabling", rise, awaitingTicks);
                awaitingTeleport = false;
                toggle(); // Meteor proper disable
            }
            return;
        }

        if (!sequenceActive) return;

        ticks++;

        if (pearl == null) {
            for (EnderPearlEntity found : mc.world.getEntitiesByClass(EnderPearlEntity.class,
                new Box(mc.player.getBlockPos()).expand(64), e -> e.getOwner() == mc.player && e.getId() > highestPearlId)) {
                pearl = found;
                debug("pearl found id=%d pos=%s vel=%s", pearl.getId(), pearl.getEntityPos(), pearl.getVelocity());
                break;
            }
        }
        if (pearl == null) {
            if (ticks > 40) reset();
            return;
        }
        if (!pearl.isAlive()) {
            debug("pearl gone before wind charge");
            reset();
            return;
        }

        if (ticks >= windDelay.get()) {
            windCharge();
            preTeleportY = mc.player.getY();
            awaitingTeleport = true;
            awaitingTicks = 0;
            reset();
        }
    }

    private void start() {
        if (mc.player == null || mc.interactionManager == null || mc.world == null) return;
        if (!InvUtils.findInHotbar(Items.ENDER_PEARL).found()) return;
        if (!InvUtils.findInHotbar(Items.WIND_CHARGE).found()) return;

        highestPearlId = Integer.MIN_VALUE;
        for (EnderPearlEntity existing : mc.world.getEntitiesByClass(EnderPearlEntity.class,
            new Box(mc.player.getBlockPos()).expand(64), e -> e.getOwner() == mc.player)) {
            highestPearlId = Math.max(highestPearlId, existing.getId());
        }
        if (highestPearlId == Integer.MIN_VALUE) highestPearlId = -1;

        sequenceActive = true;
        pearl = null;
        ticks = 0;

        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        silentLook(oldYaw, -90.0f);
        throwItem(Items.ENDER_PEARL);
        restore(oldYaw, oldPitch);
        debug("pearl thrown, waiting %d ticks", windDelay.get());
    }

    private void windCharge() {
        Vec3d origin = new Vec3d(mc.player.getX(), mc.player.getEyeY(), mc.player.getZ());
        Vec3d move = mc.player.getMovement();
        Vec3d inherited = new Vec3d(move.x, mc.player.isOnGround() ? 0 : move.y, move.z);

        // Pearl physics: velocity *= 0.99, then gravity 0.03 is subtracted.
        Vec3d pos = pearl.getEntityPos();
        Vec3d vel = pearl.getVelocity();
        debug("intercept solve: pearl pos=%s vel=%s inherited=%s", pos, vel, inherited);

        double bestError = Double.POSITIVE_INFINITY;
        int bestTicks = 1;
        Vec3d bestDir = null;
        for (int k = 1; k <= 60; k++) {
            vel = vel.multiply(0.99).add(0, -0.03, 0);
            pos = pos.add(vel);
            Vec3d targetVec = pos.subtract(origin).subtract(inherited.multiply(k));
            double error = Math.abs(targetVec.length() - 1.5 * k);
            if (error < bestError) {
                bestError = error;
                bestTicks = k;
                bestDir = targetVec;
            }
        }
        if (bestDir == null || bestDir.length() < 1.0E-6) return;

        Vec3d dir = bestDir.normalize();
        float yaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        float pitch = (float) -Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, dir.y))));

        debug("wind intercept at +%d ticks, yaw=%.2f pitch=%.2f error=%.2f",
            bestTicks, yaw, pitch, bestError);

        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        silentLook(yaw, pitch);
        throwItem(Items.WIND_CHARGE);
        restore(oldYaw, oldPitch);
    }

    private void silentLook(float yaw, float pitch) {
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
            yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));
    }

    private void restore(float yaw, float pitch) {
        if (!restoreView.get()) return;
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
    }

    private void throwItem(Item item) {
        var found = InvUtils.findInHotbar(item);
        if (!found.found()) return;
        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(found.slot(), false)) return;
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        InvUtils.swap(previous, false);
    }

    private void reset() {
        sequenceActive = false;
        pearl = null;
        ticks = 0;
    }
}
