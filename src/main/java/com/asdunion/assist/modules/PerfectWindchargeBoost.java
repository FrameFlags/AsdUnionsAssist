package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** Forces the strongest upward velocity whenever your own wind charge bursts near you. */
public class PerfectWindchargeBoost extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> upwardVelocity = sgGeneral.add(new DoubleSetting.Builder()
        .name("upward-velocity")
        .description("Vertical speed applied when your wind charge bursts. Higher = bigger boost.")
        .defaultValue(3.2)
        .min(0.1)
        .max(10)
        .sliderRange(0.1, 6)
        .build()
    );

    private final Setting<Boolean> keepHorizontal = sgGeneral.add(new BoolSetting.Builder()
        .name("keep-horizontal")
        .description("Keep your sideways momentum instead of launching straight up.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> clearFallDamage = sgGeneral.add(new BoolSetting.Builder()
        .name("clear-fall-distance")
        .description("Reset fall distance on the boost so you do not take fall damage on landing.")
        .defaultValue(true)
        .build()
    );

    private final Map<Integer, Vec3d> chargePositions = new HashMap<>();
    private final Map<Integer, Entity> chargeOwners = new HashMap<>();

    public PerfectWindchargeBoost() {
        super(AsdUnionsAssist.CATEGORY, "perfect-windcharge-boost",
            "Always applies the best upward boost when you windburst yourself.");
    }

    @Override
    public void onDeactivate() {
        chargePositions.clear();
        chargeOwners.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        Set<Integer> current = new HashSet<>();
        Box area = new Box(mc.player.getBlockPos()).expand(8);

        for (WindChargeEntity charge : mc.world.getEntitiesByClass(WindChargeEntity.class, area, e -> true)) {
            current.add(charge.getId());
            chargePositions.put(charge.getId(), charge.getEntityPos());
            chargeOwners.put(charge.getId(), charge.getOwner());
        }

        Iterator<Integer> iterator = chargePositions.keySet().iterator();
        while (iterator.hasNext()) {
            int id = iterator.next();
            Vec3d pos = chargePositions.get(id);
            iterator.remove();

            // Still alive: it did not burst yet.
            if (current.contains(id)) {
                continue;
            }

            Entity owner = chargeOwners.remove(id);
            if (owner != mc.player || pos == null) continue;
            if (pos.distanceTo(mc.player.getEntityPos()) > 5) continue;

            Vec3d velocity = mc.player.getVelocity();
            if (velocity.y < 0.1) continue; // the burst did not push us upward

            double vertical = upwardVelocity.get();
            if (keepHorizontal.get()) {
                mc.player.setVelocity(velocity.x, vertical, velocity.z);
            } else {
                mc.player.setVelocity(0, vertical, 0);
            }

            if (clearFallDamage.get()) mc.player.fallDistance = 0;
        }
    }
}
