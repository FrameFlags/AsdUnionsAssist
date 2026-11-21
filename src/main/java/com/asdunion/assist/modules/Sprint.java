package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;

public class Sprint extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> sprintInWater = sgGeneral.add(new BoolSetting.Builder()
        .name("sprint-in-water")
        .description("Keep sprinting while touching water.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> sprintWhileStationary = sgGeneral.add(new BoolSetting.Builder()
        .name("sprint-while-stationary")
        .description("Keep sprinting even with no movement input. Off by default to stay closer to vanilla behavior.")
        .defaultValue(false)
        .build()
    );

    public Sprint() {
        // Named "perma-sprint" on purpose: Meteor's built-in "sprint" name is
        // dereferenced by its mixins via Modules.get().get(Sprint.class), and
        // registering a second module with that name would remove the built-in
        // and crash those mixins on a null lookup.
        super(AsdUnionsAssist.CATEGORY, "perma-sprint",
            "Keeps sprinting continuously instead of stopping and starting on flat ground.");
    }

    @Override
    public void onActivate() {
        warning("Leave Meteor's built-in Sprint off; this module replaces the sprint behavior on its own.");
    }

    @EventHandler(priority = EventPriority.HIGH)
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (mc.player.isSprinting()) return;
        if (mc.player.isGliding()) return;
        if (!sprintInWater.get() && mc.player.isTouchingWater()) return;

        if (!sprintWhileStationary.get()) {
            float movement = Math.abs(mc.player.forwardSpeed) + Math.abs(mc.player.sidewaysSpeed);
            if (movement < 0.01f) return;
        }

        // Re-assert sprint every tick. Meteor's Sprint runs strict checks
        // (hunger, partial water contact, collisions) that make it flicker off;
        // this one only stops when a setting above says so.
        mc.player.setSprinting(true);
    }
}
