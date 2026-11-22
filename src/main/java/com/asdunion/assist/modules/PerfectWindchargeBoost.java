package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/** Forces the strongest possible upward velocity whenever your own wind charge bursts. */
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

    private static double velocityBeforeBurst;
    private static final MinecraftClient CLIENT = MinecraftClient.getInstance();

    public PerfectWindchargeBoost() {
        super(AsdUnionsAssist.CATEGORY, "perfect-windcharge-boost",
            "Always applies the best upward boost when you windburst yourself.");
    }

    public static PerfectWindchargeBoost get() {
        return Modules.get().get(PerfectWindchargeBoost.class);
    }

    /** Called from the mixin right before the wind charge explosion is created. */
    public static void onBurstStart() {
        if (CLIENT.player != null) velocityBeforeBurst = CLIENT.player.getVelocity().y;
    }

    /** Called from the mixin after vanilla knockback has been applied. */
    public static void onBurstEnd(Vec3d pos, Entity owner) {
        PerfectWindchargeBoost module = get();
        if (module == null || !module.isActive() || CLIENT.player == null) return;
        if (owner != CLIENT.player) return; // only our own wind charges

        // Only override when the burst actually pushed us upward.
        if (CLIENT.player.getVelocity().y <= velocityBeforeBurst + 0.01) return;

        double vertical = module.upwardVelocity.get();
        Vec3d velocity = CLIENT.player.getVelocity();
        if (module.keepHorizontal.get()) {
            CLIENT.player.setVelocity(velocity.x, vertical, velocity.z);
        } else {
            CLIENT.player.setVelocity(0, vertical, 0);
        }

        if (module.clearFallDamage.get()) CLIENT.player.fallDistance = 0;
    }
}
