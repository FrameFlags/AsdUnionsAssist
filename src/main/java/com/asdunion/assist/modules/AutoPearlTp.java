package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Detects a player suddenly appearing above you and fires PearlTp, which
 * teleports you up so a Mace slam can land on them.
 */
public class AutoPearlTp extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Keybind> keybind = sgGeneral.add(new KeybindSetting.Builder()
        .name("keybind")
        .description("Arm the trigger. It turns itself off after the next teleport.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Double> height = sgGeneral.add(new DoubleSetting.Builder()
        .name("height-above")
        .description("How many blocks above you the player must be.")
        .defaultValue(6.0)
        .min(2.0)
        .max(64.0)
        .sliderRange(2.0, 30.0)
        .build()
    );

    private final Setting<Double> radius = sgGeneral.add(new DoubleSetting.Builder()
        .name("horizontal-radius")
        .description("Maximum horizontal distance to the player above you.")
        .defaultValue(8.0)
        .min(1.0)
        .max(64.0)
        .sliderRange(1.0, 32.0)
        .build()
    );

    private final Setting<Boolean> requireSudden = sgGeneral.add(new BoolSetting.Builder()
        .name("require-sudden")
        .description("Only trigger if the player teleported/jumped up suddenly or just appeared.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> cooldown = sgGeneral.add(new IntSetting.Builder()
        .name("cooldown")
        .description("Ticks between automatic teleports.")
        .defaultValue(80)
        .min(20)
        .max(400)
        .sliderRange(20, 200)
        .build()
    );

    private final Map<Integer, Double> lastY = new HashMap<>();
    private final Set<Integer> seen = new HashSet<>();
    private int cooldownTicks;
    private boolean keyWasPressed;

    public AutoPearlTp() {
        super(AsdUnionsAssist.CATEGORY, "auto-pearl-tp",
            "Teleport up automatically when a player suddenly appears above you (requires Mace).");
    }

    @Override
    public void onDeactivate() {
        lastY.clear();
        seen.clear();
        cooldownTicks = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;
        if (cooldownTicks > 0) cooldownTicks--;

        // Keybind arms a single shot. Pressing again re-arms it.
        boolean pressed = keybind.get().isPressed();
        if (pressed && !keyWasPressed && !isActive()) toggle();
        keyWasPressed = pressed;
        if (!isActive()) return;

        // Master enable lives in the Mace module.
        Mace mace = Modules.get().get(Mace.class);
        if (mace == null || !mace.isActive() || !mace.isAutoPearlTpEnabled()) {
            trackPlayers();
            return;
        }
        if (cooldownTicks > 0) {
            trackPlayers();
            return;
        }

        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player || !player.isAlive()) continue;

            Vec3d delta = player.getEntityPos().subtract(mc.player.getEntityPos());
            double horizontal = Math.hypot(delta.x, delta.z);
            if (horizontal > radius.get()) continue;
            if (delta.y < height.get()) continue;

            boolean sudden = false;
            Double previous = lastY.get(player.getId());
            if (requireSudden.get()) {
                if (previous == null || !seen.contains(player.getId())) sudden = true;
                else if (delta.y > 0 && player.getY() - previous > 3.0) sudden = true;
                if (!sudden) continue;
            }

            trackPlayers();
            PearlTp pearlTp = Modules.get().get(PearlTp.class);
            if (pearlTp != null && !pearlTp.isActive()) pearlTp.toggle();
            PearlTp.trigger();
            cooldownTicks = cooldown.get();
            toggle(); // one-shot: disarm after firing
            return;
        }

        trackPlayers();
    }

    private void trackPlayers() {
        if (mc.world == null) return;
        Set<Integer> current = new HashSet<>();
        for (PlayerEntity player : mc.world.getPlayers()) {
            if (player == mc.player) continue;
            current.add(player.getId());
            lastY.put(player.getId(), player.getY());
        }
        seen.clear();
        seen.addAll(current);
    }
}
