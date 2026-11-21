package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.entity.player.DoItemUseEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

public class FastXp extends Module {
    private static final int TICKS_PER_SECOND = 20;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> speed = sgGeneral.add(new IntSetting.Builder()
        .name("speed")
        .description("Bottles thrown per second while holding right-click. Vanilla is about 5; 20 throws every tick and may get you kicked on strict servers.")
        .defaultValue(10)
        .min(1)
        .max(TICKS_PER_SECOND)
        .sliderRange(1, TICKS_PER_SECOND)
        .build()
    );

    // Fractional rate accumulator: add `speed` each tick and throw for every 20
    // accumulated. Starts full so the first held tick throws immediately.
    private int budget = TICKS_PER_SECOND;

    public FastXp() {
        super(AsdUnionsAssist.CATEGORY, "fast-xp",
            "Throw XP bottles much faster while holding right-click, at a configurable speed.");
    }

    @Override
    public void onActivate() {
        budget = TICKS_PER_SECOND;
    }

    @Override
    public void onDeactivate() {
        budget = TICKS_PER_SECOND;
    }

    @EventHandler
    private void onDoItemUse(DoItemUseEvent event) {
        // Vanilla's own right-click handling would throw a bottle every 4 ticks on
        // top of ours, making `speed` meaningless. Cancel it while we are handling
        // XP so there is exactly one throw source, then drive all throws from onTick.
        if (canThrow()) event.cancel();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            reset();
            return;
        }
        // A right-click stays "pressed" behind a GUI; reset the budget there so
        // closing a screen cannot trigger an immediate queued throw.
        if (mc.currentScreen != null || !mc.player.isAlive() || mc.player.isSpectator()) {
            reset();
            return;
        }
        if (!mc.options.useKey.isPressed()) {
            reset();
            return;
        }
        // Not due yet: keep the accumulated budget and simply wait for the next tick.
        if (!isTimeToThrow()) return;

        Hand hand = bottleHand();
        if (hand == null) {
            reset();
            return;
        }

        // Bypasses the client-side 4-tick item-use cooldown that normally spaces
        // throws out. XP bottles set no server cooldown; interactItem's only gate
        // is spectator mode, which is handled above.
        mc.interactionManager.interactItem(mc.player, hand);
    }

    private boolean canThrow() {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return false;
        if (mc.currentScreen != null || !mc.player.isAlive() || mc.player.isSpectator()) return false;
        return mc.options.useKey.isPressed() && bottleHand() != null;
    }

    private boolean isTimeToThrow() {
        budget += speed.get();
        if (budget < TICKS_PER_SECOND) return false;
        budget -= TICKS_PER_SECOND;
        return true;
    }

    /** Main hand wins so exactly one bottle is thrown per scheduled tick. */
    private Hand bottleHand() {
        if (mc.player.getStackInHand(Hand.MAIN_HAND).getItem() == Items.EXPERIENCE_BOTTLE) {
            return Hand.MAIN_HAND;
        }
        if (mc.player.getStackInHand(Hand.OFF_HAND).getItem() == Items.EXPERIENCE_BOTTLE) {
            return Hand.OFF_HAND;
        }
        return null;
    }

    private void reset() {
        budget = TICKS_PER_SECOND;
    }
}
