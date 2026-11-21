package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;
import net.minecraft.registry.Registries;

import java.util.HashSet;
import java.util.Set;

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

    private final Setting<Set<EntityType<?>>> entities = sgGeneral.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Attack these entity types. Use Meteor's entity picker; groups like 'animal' and 'monster' work too.")
        .onlyAttackable()
        .defaultValue(defaultEntities().toArray(new EntityType[0]))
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

    private final Setting<Boolean> postLandingSlam = sgGeneral.add(new BoolSetting.Builder()
        .name("post-landing-slam")
        .description("Keep the slam swap active briefly after landing. Helps on high-ping servers where the server still sees you airborne when it processes the hit.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> postLandingTicks = sgGeneral.add(new IntSetting.Builder()
        .name("post-landing-ticks")
        .description("How many ticks after landing to still use the slam mace. Raise this if the swap fires too early on a laggy connection.")
        .defaultValue(5)
        .min(0)
        .max(20)
        .sliderRange(0, 20)
        .visible(postLandingSlam::get)
        .build()
    );

    private boolean wasOnGround = true;
    private float peakFall;
    private int landingGrace;
    private int prevSlot = -1;
    private int backTimer;
    private boolean awaitingBack;

    public Mace() {
        super(AsdUnionsAssist.CATEGORY, "mace",
            "Attribute-swaps to your best mace when you attack a selected entity: Breach on the ground, Density for smashes.");
    }

    @Override
    public void onDeactivate() {
        restoreOwnSlot();
        resetFallTracking();
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (awaitingBack) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        Entity target = event.entity;
        if (target == null || target == mc.player) return;
        if (!entities.get().contains(target.getType())) return;

        boolean slam = canSmash();
        int slot = findMaceSlot(slam);
        if (slot == -1) return;
        if (slot == mc.player.getInventory().getSelectedSlot()) return;

        // Attribute swap: sync the new carried item to the server before the attack packet
        // is sent, then restore it after the server has processed the hit.
        // Track the original slot ourselves - InvUtils' static previousSlot is shared with
        // Meteor's own AttributeSwap and must not be relied on here.
        prevSlot = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slot, false)) {
            prevSlot = -1;
            return;
        }
        awaitingBack = true;
        backTimer = swapBackDelay.get();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        // TickEvent.Post also fires without a world (e.g. after a disconnect).
        if (mc.player == null || mc.interactionManager == null) {
            clearSwap();
            resetFallTracking();
            return;
        }

        if (landingGrace > 0) landingGrace--;

        // Remember a real fall while airborne, then open a short grace window on landing.
        boolean onGround = mc.player.isOnGround();
        boolean validFall = !mc.player.isGliding() && !mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING);
        if (onGround) {
            if (!wasOnGround && validFall && peakFall > slamThreshold.get().floatValue() && postLandingSlam.get()) {
                landingGrace = postLandingTicks.get();
            }
            peakFall = 0;
        } else if (validFall) {
            peakFall = Math.max(peakFall, (float) mc.player.fallDistance);
        }
        wasOnGround = onGround;

        if (!awaitingBack) return;
        if (backTimer-- > 0) return;
        restoreOwnSlot();
    }

    private void restoreOwnSlot() {
        if (awaitingBack && prevSlot != -1 && mc.player != null && mc.interactionManager != null) {
            InvUtils.swap(prevSlot, false);
        }
        clearSwap();
    }

    private void clearSwap() {
        awaitingBack = false;
        backTimer = 0;
        prevSlot = -1;
    }

    private void resetFallTracking() {
        wasOnGround = true;
        peakFall = 0;
        landingGrace = 0;
    }

    /**
     * Default selection for the entity picker: all animals (creatures), all
     * hostile mobs (monsters), and players.
     */
    private static Set<EntityType<?>> defaultEntities() {
        Set<EntityType<?>> types = new HashSet<>();
        for (EntityType<?> type : Registries.ENTITY_TYPE) {
            SpawnGroup group = type.getSpawnGroup();
            if (type == EntityType.PLAYER || group == SpawnGroup.CREATURE || group == SpawnGroup.MONSTER) {
                types.add(type);
            }
        }
        return types;
    }

    /**
     * Vanilla smash conditions, plus an optional short grace window after landing:
     * on a laggy server the server may still consider the hit airborne when it
     * processes the attack packet, even though the client already touched down.
     */
    private boolean canSmash() {
        if (mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;

        if (landingGrace > 0) return true;

        if (mc.player.isOnGround()) {
            // Same-tick landing: the tick handler resets peakFall, so this covers
            // a click that lands between the physics tick and the next frame.
            return postLandingSlam.get() && peakFall > slamThreshold.get().floatValue();
        }

        return mc.player.fallDistance > slamThreshold.get().floatValue();
    }

    /**
     * Finds the best mace in the hotbar for the current attack type.
     * Returns -1 when there is no mace at all.
     */
    private int findMaceSlot(boolean slam) {
        // Smash hits (including the post-landing grace) score DENSITY only, so a
        // lower-level Density mace always beats any Breach mace. Normal ground
        // hits score BREACH only. Within each case the highest level wins.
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
