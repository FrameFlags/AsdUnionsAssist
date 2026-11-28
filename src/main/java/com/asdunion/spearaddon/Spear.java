package com.asdunion.spearaddon;

import com.asdunion.assist.AsdUnionsAssist;
import com.asdunion.assist.modules.Mace;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.InteractItemEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.meteor.KeyEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.orbit.EventHandler;
import org.lwjgl.glfw.GLFW;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PiercingWeaponComponent;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

public class Spear extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> onlyWhenHoldingSpear = sgGeneral.add(new BoolSetting.Builder()
        .name("only-when-holding-spear")
        .description("Only swap when a spear is already in your main hand.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Keybind> lungeKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("lunge-key")
        .description("Press this key to attribute-swap to your best Lunge spear and strike the target for a lunge boost. V by default.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_V))
        .build()
    );

    private final Setting<Keybind> swapOnlyKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("lunge-swap-key")
        .description("Swap to your best Lunge spear and keep it in hand for a manual lunge click.")
        .defaultValue(Keybind.fromKey(GLFW.GLFW_KEY_B))
        .build()
    );

    private final Setting<Boolean> requireLunge = sgGeneral.add(new BoolSetting.Builder()
        .name("require-lunge")
        .description("Only swap to a spear that has the Lunge enchantment.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> swapBackDelay = sgGeneral.add(new IntSetting.Builder()
        .name("swap-back-delay")
        .description("Ticks to wait after the hit before returning to your original item.")
        .defaultValue(2)
        .min(0)
        .max(20)
        .build()
    );

    private final Setting<Boolean> swapOnAttack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-on-attack")
        .description("Swap to a spear on normal attacks. Off by default so mace hits stay mace hits.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> neglectLungeHunger = sgGeneral.add(new BoolSetting.Builder()
        .name("neglect-lunge-hunger")
        .description("Suppress the hunger/exhaustion cost of a Lunge jab. Works for real in singleplayer/LAN (integrated server); on a remote server only the local hunger bar is hidden - the server still consumes food.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoAttackHeldSpear = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-attack-held-spear")
        .description("While this module is active and a spear is held, auto-aim and hold the charged height attack so the spear pierces the target and starts triple pop.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> spearDebug = sgGeneral.add(new BoolSetting.Builder()
        .name("spear-debug-log")
        .description("Log right-click lunge decisions to latest.log.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> rightClickSword = sgGeneral.add(new BoolSetting.Builder()
        .name("right-click-sword-lunge")
        .description("Right click while holding a sword to swap to your best Lunge spear and strike.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoAim = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-aim")
        .description("On a missed click, silently rotate to the nearest target and attack it with the spear.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> targetRange = sgGeneral.add(new DoubleSetting.Builder()
        .name("target-range")
        .description("Auto-aim range. Lunge spears have extended reach.")
        .defaultValue(5.5)
        .min(1)
        .max(10)
        .sliderRange(1, 8)
        .visible(autoAim::get)
        .build()
    );

    private final Setting<Double> targetAngle = sgGeneral.add(new DoubleSetting.Builder()
        .name("target-angle")
        .description("Maximum degrees away from your crosshair an entity can be.")
        .defaultValue(70)
        .min(5)
        .max(180)
        .sliderRange(5, 180)
        .visible(autoAim::get)
        .build()
    );

    private int prevSlot = -1;
    private int backTimer;
    private boolean awaitingBack;
    private int rightClickCooldown;
    private boolean autoCharging;
    private boolean striking;

    private void debug(String format, Object... args) {
        if (!spearDebug.get()) return;
        MeteorClient.LOG.info("[SpearLunge] " + String.format(format, args));
    }

    public Spear() {
        super(AsdUnionsAssist.CATEGORY, "spear",
            "Swaps to the best Lunge spear on attack, with missed-click auto aim and a lunge keybind.");
    }

    @Override
    public void onDeactivate() {
        restoreOwnSlot();
    }

    /** Right click with a sword: perform the same lunge swap as the lunge key. */
    @EventHandler
    private void onInteractItem(InteractItemEvent event) {
        if (!isActive()) return;
        if (!rightClickSword.get() || event.hand != Hand.MAIN_HAND) return;
        if (rightClickCooldown > 0) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        ItemStack held = mc.player.getMainHandStack();
        debug("right click: active=%s held=%s isSword=%s cooldown=%d",
            isActive(), held.getItem().getName().getString(), held.isIn(ItemTags.SWORDS), rightClickCooldown);
        if (held.isEmpty() || !held.isIn(ItemTags.SWORDS)) return;
        int lungeSlot = findLungeSpearSlot();
        debug("lunge spear slot=%d", lungeSlot);
        if (lungeSlot == -1) return; // nothing to swap to - leave vanilla use alone

        // This trigger is explicitly a sword right click, so it intentionally
        // works even when onlyWhenHoldingSpear is enabled.
        event.toReturn = ActionResult.SUCCESS;
        rightClickCooldown = 5;

        Entity target = null;
        if (mc.crosshairTarget instanceof EntityHitResult hit && isValid(hit.getEntity())) {
            target = hit.getEntity();
        } else if (autoAim.get()) {
            target = pickTarget();
        }

        lungeStrike(target);
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        // Swapping here is too late - the attack has already gone out.
        // swapOnAttack is handled in onDoAttack before the attack is sent.
    }

    @EventHandler
    private void onDoAttack(DoAttackEvent event) {
        if (striking) return;
        if (!swapOnAttack.get() || !autoAim.get() || !allowed()) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (mc.crosshairTarget instanceof EntityHitResult hit && isValid(hit.getEntity())) return;

        Entity target = pickTarget();
        if (target == null) return;

        int slot = findLungeSpearSlot();
        if (slot == -1) return;
        event.cancel();
        spearStrike(target, slot);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player != null && neglectLungeHunger.get() && LungeHungerState.isSuppressed()) {
            mc.player.getHungerManager().setFoodLevel(20);
            mc.player.getHungerManager().setSaturationLevel(5.0f);
        }
        if (rightClickCooldown > 0) rightClickCooldown--;
        boolean shouldCharge = isActive() && autoAttackHeldSpear.get()
            && mc.player != null && mc.world != null && mc.interactionManager != null;
        if (shouldCharge) {
            ItemStack held = mc.player.getMainHandStack();
            shouldCharge = !held.isEmpty() && held.isIn(ItemTags.SPEARS) && Mace.isTriplePopWaiting();
        }
        if (shouldCharge) {
            Entity target = pickTarget();
            if (isValid(target)) {
                float yaw = (float) Rotations.getYaw(target);
                float pitch = (float) Rotations.getPitch(target, Target.Body);
                mc.player.setYaw(yaw);
                mc.player.setPitch(pitch);
                mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                    yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));
                if (!autoCharging) {
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    autoCharging = true;
                    debug("charged spear attack started on %s", target.getName().getString());
                }
            } else if (autoCharging) {
                autoCharging = false;
                mc.interactionManager.stopUsingItem(mc.player);
            }
        } else if (autoCharging) {
            autoCharging = false;
            mc.interactionManager.stopUsingItem(mc.player);
        }
        if (mc.player == null || mc.interactionManager == null) {
            clearSwap();
            return;
        }
        if (!awaitingBack) return;
        if (backTimer-- > 0) return;
        restoreOwnSlot();
    }

    /** Press the bound key to attribute-swap to a Lunge spear and strike. */
    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press) return;

        if (swapOnlyKey.get().matches(event.input)) {
            event.cancel();
            swapToLungeSpear();
            return;
        }

        if (!lungeKey.get().matches(event.input)) return;
        if (mc.player == null || mc.interactionManager == null || mc.world == null) return;

        Entity target = null;
        if (mc.crosshairTarget instanceof EntityHitResult hit && isValid(hit.getEntity())) {
            target = hit.getEntity();
        } else if (autoAim.get()) {
            target = pickTarget();
        }

        if (target != null) {
            event.cancel();
            lungeStrike(target);
        } else {
            // No target: just hold the Lunge spear ready for the next attack.
            lungeStrike(null);
        }
    }

    /** Swap only - leaves the Lunge spear equipped so a manual click uses it. */
    private void swapToLungeSpear() {
        if (mc.player == null || mc.interactionManager == null) return;
        int slot = findLungeSpearSlot();
        debug("swap-only: slot=%d", slot);
        if (slot == -1 || slot == mc.player.getInventory().getSelectedSlot()) return;
        if (!InvUtils.swap(slot, false)) return;
        // Keep it equipped: cancel any pending swap-back so the spear cannot be
        // swapped away before the player's lunge click lands.
        clearSwap();
    }

    private void lungeStrike(Entity target) {
        int slot = findLungeSpearSlot();
        debug("lungeStrike: target=%s slot=%d", target == null ? "none" : target.getName().getString(), slot);
        if (slot == -1) return;
        if (target == null) {
            spearStrikeAir(slot);
            return;
        }
        spearStrike(target, slot);
    }

    /**
     * Lunge only activates on a jab. The spear's jab cooldown must be bypassed
     * by swapping from a low-cooldown item and attacking in the SAME tick.
     */
    private void spearStrike(Entity target, int spearSlot) {
        if (mc.player == null || mc.interactionManager == null) return;
        if (!isValid(target)) return;
        if (!canLunge()) {
            debug("lunge skipped: %s", lungeBlockReason());
            return;
        }
        double dx = target.getX() - mc.player.getX();
        double dz = target.getZ() - mc.player.getZ();
        double horizontal = Math.hypot(dx, dz);
        if (horizontal < 2.0 || horizontal > 4.5) {
            debug("lunge skipped: horizontal distance %.2f outside 2-4.5", horizontal);
            return;
        }

        striking = true;
        try {
            int original = mc.player.getInventory().getSelectedSlot();
            clearSwap();
            prevSlot = original;

            // If we are already holding the spear there is no pre-swap item,
            // so the jab uses the spear's own cooldown and Lunge cannot chain.
            if (original == spearSlot) {
                int lowCooldown = findLowCooldownSlot();
                debug("already holding spear: pre-swap to low cooldown slot %d", lowCooldown);
                if (lowCooldown != -1 && lowCooldown != spearSlot) InvUtils.swap(lowCooldown, false);
            }

            float yaw = (float) Rotations.getYaw(target);
            float pitch = (float) Rotations.getPitch(target, Target.Body);
            float oldYaw = mc.player.getYaw();
            float oldPitch = mc.player.getPitch();
            mc.player.setYaw(yaw);
            mc.player.setPitch(pitch);
            mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));

            InvUtils.swap(spearSlot, false);
            if (neglectLungeHunger.get()) LungeHungerState.arm(150);
            usePiercingAttackOrFallback(target);

            mc.player.setYaw(oldYaw);
            mc.player.setPitch(oldPitch);

            awaitingBack = true;
            backTimer = swapBackDelay.get();
            debug("lunge jab sent from slot %d", spearSlot);
        } finally {
            striking = false;
        }
    }

    /** A jab into the air still activates Lunge on a spear (no hit required). */
    private void spearStrikeAir(int spearSlot) {
        if (mc.player == null || mc.interactionManager == null) return;
        if (!canLunge()) {
            debug("air lunge skipped: %s", lungeBlockReason());
            return;
        }
        striking = true;
        try {
            int original = mc.player.getInventory().getSelectedSlot();
            clearSwap();
            prevSlot = original;
            if (original == spearSlot) {
                int lowCooldown = findLowCooldownSlot();
                debug("air jab: pre-swap to low cooldown slot %d", lowCooldown);
                if (lowCooldown != -1 && lowCooldown != spearSlot) InvUtils.swap(lowCooldown, false);
            }
            InvUtils.swap(spearSlot, false);
            // An air jab must still send STAB: Lunge is a post-piercing-attack
            // effect, never triggered by a swing alone.
            usePiercingAttackOrFallback(null);
            if (neglectLungeHunger.get()) LungeHungerState.arm(150);
            awaitingBack = true;
            backTimer = swapBackDelay.get();
            debug("air lunge jab from slot %d", spearSlot);
        } finally {
            striking = false;
        }
    }


    /** Send the real spear attack (STAB), which is the only path that fires Lunge. */
    private void usePiercingAttackOrFallback(Entity target) {
        if (mc.player == null || mc.interactionManager == null) return;
        ItemStack stack = mc.player.getMainHandStack();
        PiercingWeaponComponent piercing = stack.get(DataComponentTypes.PIERCING_WEAPON);
        if (piercing != null) {
            mc.interactionManager.attackWithPiercingWeapon(piercing);
        } else if (target != null) {
            mc.interactionManager.attackEntity(mc.player, target);
        }
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    /** Empty hand is the cleanest pre-swap; failing that a consumable with no cooldown. */
    private int findLowCooldownSlot() {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return i;
        }
        for (int i = 0; i < 9; i++) {
            var item = mc.player.getInventory().getStack(i).getItem();
            if (item == Items.WIND_CHARGE || item == Items.ENDER_PEARL) return i;
        }
        return -1;
    }

    private boolean canLunge() {
        return mc.player != null
            && !mc.player.isGliding()
            && mc.player.getVehicle() == null
            && !mc.player.isTouchingWater()
            && mc.player.getHungerManager().getFoodLevel() > 6;
    }

    private String lungeBlockReason() {
        if (mc.player == null) return "no player";
        if (mc.player.isGliding()) return "gliding";
        if (mc.player.getVehicle() != null) return "mounted";
        if (mc.player.isTouchingWater()) return "in water";
        if (mc.player.getHungerManager().getFoodLevel() <= 6) return "hungry (need > 6 food)";
        return "unknown";
    }

    private int findLungeSpearSlot() {
        int best = -1;
        int bestLevel = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) continue;
            int level = Utils.getEnchantmentLevel(stack, Enchantments.LUNGE);
            if (level <= 0) continue;
            if (level > bestLevel) {
                bestLevel = level;
                best = i;
            }
        }
        return best;
    }

    private boolean allowed() {
        if (mc.player == null) return false;
        if (!onlyWhenHoldingSpear.get()) return true;
        ItemStack held = mc.player.getMainHandStack();
        return !held.isEmpty() && held.isIn(ItemTags.SPEARS);
    }

    private boolean isValid(Entity entity) {
        return entity != null && entity != mc.player && entity != mc.getCameraEntity()
            && entity.isAlive() && !entity.isSpectator();
    }

    private void performSwap() {
        if (awaitingBack || mc.player == null) return;
        int slot = findSpearSlot();
        if (slot == -1 || slot == mc.player.getInventory().getSelectedSlot()) return;

        prevSlot = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slot, false)) {
            prevSlot = -1;
            return;
        }
        awaitingBack = true;
        backTimer = swapBackDelay.get();
    }

    private int findSpearSlot() {
        int best = -1;
        int bestLevel = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) continue;
            int level = Utils.getEnchantmentLevel(stack, Enchantments.LUNGE);
            if (requireLunge.get() && level <= 0) continue;
            if (level > bestLevel || best == -1) {
                bestLevel = level;
                best = i;
            }
        }
        return best;
    }

    /** Crosshair target first, then the nearest living entity nearby. */
    private Entity pickTarget() {
        Entity target = findTarget();
        if (target != null) return target;
        if (!autoAim.get()) return null;
        target = findLooseTarget();
        debug("loose target fallback: %s", target == null ? "none" : target.getName().getString());
        return target;
    }

    private Entity findLooseTarget() {
        if (mc.player == null || mc.world == null) return null;
        Box area = mc.player.getBoundingBox().expand(targetRange.get());
        Entity best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Entity entity : mc.world.getOtherEntities(mc.player, area,
            e -> !e.isSpectator() && e.canHit() && isValid(e))) {
            if (!(entity instanceof LivingEntity living) || living.isDead()) continue;
            double d = entity.distanceTo(mc.player);
            if (d > targetRange.get() || d >= bestDist) continue;
            bestDist = d;
            best = entity;
        }
        return best;
    }

    private Entity findTarget() {
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        double range = targetRange.get();
        Vec3d end = start.add(look.multiply(range));

        Box searchBox = mc.player.getBoundingBox().stretch(look.multiply(range)).expand(1.0);
        double cosLimit = Math.cos(Math.toRadians(targetAngle.get()));
        Entity best = null;
        double bestDist = Double.POSITIVE_INFINITY;

        for (Entity entity : mc.world.getOtherEntities(mc.player, searchBox,
            e -> !e.isSpectator() && e.canHit())) {
            if (!(entity instanceof LivingEntity living) || living.isDead()) continue;
            if (!PlayerUtils.canSeeEntity(entity)) continue;

            Vec3d to = entity.getBoundingBox().getCenter().subtract(start);
            double dist = to.length();
            if (dist > range || dist < 1.0E-6) continue;
            if (look.dotProduct(to.multiply(1.0 / dist)) < cosLimit) continue;
            if (!entity.getBoundingBox().expand(0.15).raycast(start, end).isPresent()) continue;

            if (dist < bestDist) {
                bestDist = dist;
                best = entity;
            }
        }
        return best;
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
}
