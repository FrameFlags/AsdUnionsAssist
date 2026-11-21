package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;

public class Mace extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Double> slamThreshold = sgGeneral.add(new DoubleSetting.Builder()
        .name("slam-threshold")
        .description("Minimum fall distance before a mace smash is possible (vanilla: 1.5 blocks).")
        .defaultValue(1.5)
        .min(0)
        .max(50)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Integer> swapBackDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-back-delay")
        .description("Ticks to wait after the hit before returning to your original item.")
        .defaultValue(2)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Boolean> playersOnly = sgGeneral.add(new BoolSetting.Builder()
        .name("players-only")
        .description("Only swap when the attack target is a player.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> breachOnGround = sgGeneral.add(new BoolSetting.Builder()
        .name("breach-on-ground")
        .description("Prefer a Breach mace for normal, grounded attacks.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> densityOnSlam = sgGeneral.add(new BoolSetting.Builder()
        .name("density-on-slam")
        .description("Prefer a Density mace when a smash attack is possible.")
        .defaultValue(true)
        .build()
    );

    private int backTimer;
    private boolean awaitingBack;

    public Mace() {
        super(AsdUnionsAssist.CATEGORY, "mace",
            "Attribute-swaps to your best mace when you attack a player: Breach on the ground, Density for smashes.");
    }

    @Override
    public void onDeactivate() {
        // Don't leave the player stuck holding the mace, or leave Meteor's
        // global previousSlot set for other modules to trip over.
        if (awaitingBack) {
            if (mc.player != null && mc.interactionManager != null) InvUtils.swapBack();
            else InvUtils.previousSlot = -1;
        }
        awaitingBack = false;
        backTimer = 0;
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (awaitingBack) return;
        if (mc.player == null || mc.world == null) return;

        Entity target = event.entity;
        if (target == null || target == mc.player) return;
        if (playersOnly.get() && !(target instanceof PlayerEntity)) return;

        boolean slam = canSmash();
        int slot = findMaceSlot(slam);
        if (slot == -1) return;
        if (slot == mc.player.getInventory().getSelectedSlot()) return;

        // Attribute swap: sync the new carried item to the server before the attack packet
        // is sent, then restore it after the server has processed the hit.
        if (!InvUtils.swap(slot, true)) return;
        awaitingBack = true;
        backTimer = swapBackDelay.get();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (!awaitingBack) return;

        // TickEvent.Post also fires without a world (e.g. after a disconnect).
        // InvUtils.swapBack() is not null-safe, so abandon the pending swap.
        if (mc.player == null || mc.interactionManager == null) {
            awaitingBack = false;
            backTimer = 0;
            InvUtils.previousSlot = -1;
            return;
        }

        if (backTimer-- > 0) return;
        InvUtils.swapBack();
        awaitingBack = false;
    }

    /**
     * Vanilla mace smash conditions: airborne, not gliding, no Slow Falling,
     * and enough accumulated fall distance.
     */
    private boolean canSmash() {
        if (mc.player.isOnGround() || mc.player.isGliding()) return false;
        if (mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        return mc.player.fallDistance > slamThreshold.get().floatValue();
    }

    /**
     * Finds the best mace in the hotbar for the current attack type.
     * Returns -1 when there is no mace at all.
     */
    private int findMaceSlot(boolean slam) {
        var enchant = slam ? Enchantments.DENSITY : Enchantments.BREACH;

        int anyMace = -1;
        int bestMace = -1;
        int bestLevel = 0;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof MaceItem)) continue;

            if (anyMace == -1) anyMace = i;

            int level = Utils.getEnchantmentLevel(stack, enchant);
            if (level > bestLevel) {
                bestLevel = level;
                bestMace = i;
            }
        }

        boolean preferEnchanted = slam ? densityOnSlam.get() : breachOnGround.get();
        if (preferEnchanted && bestMace != -1) return bestMace;
        return anyMace;
    }
}
