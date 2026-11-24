package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.HashSet;
import java.util.Set;

/** Shoots an arrow, predicts its landing block, then places a rail and a minecart there. */
public class AutoCart extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> arrowGravity = sgGeneral.add(new IntSetting.Builder()
        .name("arrow-gravity")
        .description("Gravity applied to arrows each tick, in thousandths (vanilla = 50).")
        .defaultValue(50)
        .min(1)
        .max(200)
        .sliderRange(10, 100)
        .build()
    );

    private final Setting<Integer> maxFlightTicks = sgGeneral.add(new IntSetting.Builder()
        .name("max-flight-ticks")
        .description("How many ticks to simulate an arrow before giving up.")
        .defaultValue(200)
        .min(20)
        .max(600)
        .build()
    );

    private final Setting<Integer> placeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("place-delay")
        .description("Ticks to wait after the arrow lands before placing the rail and cart.")
        .defaultValue(2)
        .min(0)
        .max(40)
        .build()
    );

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Silently rotate toward the block being placed.")
        .defaultValue(true)
        .build()
    );

    private final Set<Integer> seenArrows = new HashSet<>();
    private int trackedArrowId = -1;
    private BlockPos landingBlock;
    private int placeTimer;

    public AutoCart() {
        super(AsdUnionsAssist.CATEGORY, "auto-cart",
            "Predict where your arrow lands and place a rail with a minecart there.");
    }

    @Override
    public void onDeactivate() {
        reset();
    }

    private void reset() {
        seenArrows.clear();
        trackedArrowId = -1;
        landingBlock = null;
        placeTimer = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        Set<Integer> current = new HashSet<>();
        for (PersistentProjectileEntity arrow : mc.world.getEntitiesByClass(PersistentProjectileEntity.class,
            new net.minecraft.util.math.Box(mc.player.getBlockPos()).expand(128),
            e -> e.getOwner() == mc.player)) {
            current.add(arrow.getId());
            if (!seenArrows.contains(arrow.getId())) onArrowShot(arrow);
        }
        seenArrows.clear();
        seenArrows.addAll(current);

        if (landingBlock != null && --placeTimer <= 0) {
            BlockPos target = landingBlock;
            landingBlock = null;
            placeRailAndCart(target);
        }
    }

    private void onArrowShot(PersistentProjectileEntity arrow) {
        Vec3d pos = arrow.getEntityPos();
        Vec3d vel = arrow.getVelocity();
        double gravity = arrowGravity.get() / 1000.0;

        for (int tick = 0; tick < maxFlightTicks.get(); tick++) {
            vel = vel.multiply(0.99).add(0, -gravity, 0);
            Vec3d next = pos.add(vel);

            BlockPos block = BlockPos.ofFloored(next);
            if (!mc.world.getBlockState(block).isAir()) {
                landingBlock = block.up();
                placeTimer = placeDelay.get() + 1;
                info("Arrow landing at " + landingBlock.toShortString());
                return;
            }
            if (next.y < -64) return;
            pos = next;
        }
    }

    private void placeRailAndCart(BlockPos pos) {
        var rail = InvUtils.findInHotbar(Items.RAIL);
        var cart = InvUtils.findInHotbar(Items.MINECART);
        if (!rail.found() || !cart.found()) {
            warning("Need a rail and a minecart in the hotbar.");
            return;
        }

        if (!BlockUtils.place(pos, rail, rotate.get(), 100, false)) {
            warning("Could not place rail at " + pos.toShortString());
            return;
        }

        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(cart.slot(), false)) return;
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(
            Vec3d.ofCenter(pos), Direction.UP, pos, false));
        InvUtils.swap(previous, false);
    }
}
