package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.MaceItem;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashSet;
import java.util.Set;

public class Mace extends Module {
    public enum TargetPriority {
        Direction,
        Distance,
        Adaptive
    }

    public enum RotationMode {
        Smooth,
        Silent,
        None
    }

    public enum HoldItem {
        Any,
        Sword,
        Mace,
        Axe,
        Spear,
        Melee
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");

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

    private final Setting<HoldItem> holdItem = sgGeneral.add(new EnumSetting.Builder<HoldItem>()
        .name("requires-holding")
        .description("Only swap/auto-aim while holding this item type. Sword by default; set Any to always run.")
        .defaultValue(HoldItem.Sword)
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

    // ── Targeting / rotation ───────────────────────────────────────────────────

    private final Setting<Boolean> autoTarget = sgTargeting.add(new BoolSetting.Builder()
        .name("auto-target")
        .description("If a click misses, pick the closest target near your crosshair, rotate to it, and hit it.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showTarget = sgTargeting.add(new BoolSetting.Builder()
        .name("show-target-hitbox")
        .description("Draw the locked target in a red hitbox so you can see what the module is aiming at.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> targetRange = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-range")
        .description("Maximum distance to auto-target an entity.")
        .defaultValue(4.2)
        .min(1)
        .max(12)
        .sliderRange(1, 8)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<Double> targetAngle = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-angle")
        .description("Maximum degrees away from your crosshair an entity can be.")
        .defaultValue(70)
        .min(5)
        .max(180)
        .sliderRange(5, 180)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<Double> hitboxPadding = sgTargeting.add(new DoubleSetting.Builder()
        .name("hitbox-padding")
        .description("Extra blocks added around an entity's hitbox when testing the crosshair ray.")
        .defaultValue(0.15)
        .min(0)
        .max(1)
        .sliderRange(0, 1)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<Boolean> throughWalls = sgTargeting.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Allow auto-targeting entities hidden behind blocks.")
        .defaultValue(false)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<TargetPriority> targetPriority = sgTargeting.add(new EnumSetting.Builder<TargetPriority>()
        .name("target-priority")
        .description("How to choose between candidates: closest to crosshair, closest distance, or weighted.")
        .defaultValue(TargetPriority.Direction)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<RotationMode> rotationMode = sgTargeting.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("Smooth turns your real view naturally; Silent is an instant server-side rotation; None does not rotate.")
        .defaultValue(RotationMode.Smooth)
        .visible(autoTarget::get)
        .build()
    );

    private final Setting<Integer> turnTicks = sgTargeting.add(new IntSetting.Builder()
        .name("turn-ticks")
        .description("Ticks used to turn your real view toward the target. Lower is faster, higher is smoother.")
        .defaultValue(6)
        .min(1)
        .max(20)
        .sliderRange(1, 20)
        .visible(() -> autoTarget.get() && rotationMode.get() == RotationMode.Smooth)
        .build()
    );

    private final Setting<Boolean> elytraMacing = sgTargeting.add(new BoolSetting.Builder()
        .name("elytra-macing")
        .description("While gliding with an elytra, automatically stop flying, lock the target ahead and smash it with a mace - no click needed.")
        .defaultValue(true)
        .build()
    );

    // ── State ──────────────────────────────────────────────────────────────────

    private boolean wasOnGround = true;
    private float peakFall;
    private int landingGrace;
    private int prevSlot = -1;
    private int backTimer;
    private boolean awaitingBack;

    private Entity lockedTarget;

    private Entity rotatingTarget;
    private float rotStartYaw, rotStartPitch, rotTargetYaw, rotTargetPitch;
    private int rotTicks, rotDuration;
    private Runnable rotCallback;

    private boolean elytraEngaged;
    private int elytraTicks;
    private int elytraCooldown;

    public Mace() {
        super(AsdUnionsAssist.CATEGORY, "mace",
            "Mace attribute swap with missed-click auto aim, locked target ESP and elytra smashing.");
    }

    @Override
    public void onDeactivate() {
        restoreOwnSlot();
        resetFallTracking();
        cancelRotation();
        lockedTarget = null;
        elytraEngaged = false;
    }

    // ── Events ─────────────────────────────────────────────────────────────────

    /** Left click: preserve normal crosshair hits, otherwise attack the locked target. */
    @EventHandler(priority = EventPriority.HIGH)
    private void onDoAttack(DoAttackEvent event) {
        if (!autoTarget.get() || !holdingRequiredItem()) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())) return;

        Entity target = lockedTarget != null && isValidTarget(lockedTarget) ? lockedTarget : findTarget();
        if (target == null) return;

        lockedTarget = target;
        event.cancel();
        attackWithRotation(target);
    }

    /** Direct crosshair hits do not need to rotate - just swap before the hit. */
    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (!holdingRequiredItem()) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        if (!isValidTarget(event.entity)) return;
        lockedTarget = event.entity;
        performSwap(event.entity);
    }

    /** Interpolate the player's REAL view toward the locked target. */
    @EventHandler(priority = EventPriority.HIGH)
    private void onTickPre(TickEvent.Pre event) {
        if (rotatingTarget == null || mc.player == null) return;
        if (!rotatingTarget.isAlive() || rotTicks > rotDuration + 10) {
            cancelRotation();
            return;
        }

        rotTicks++;
        float t = Math.min(1f, rotTicks / (float) rotDuration);
        float eased = 1f - (1f - t) * (1f - t) * (1f - t); // ease-out cubic

        float delta = MathHelper.wrapDegrees(rotTargetYaw - rotStartYaw);
        mc.player.setYaw(rotStartYaw + delta * eased);
        mc.player.setPitch(rotStartPitch + (rotTargetPitch - rotStartPitch) * eased);

        if (t >= 1f) {
            Runnable callback = rotCallback;
            cancelRotation();
            if (callback != null) callback.run();
        }
    }

    @EventHandler
    private void onTickPost(TickEvent.Post event) {
        if (mc.player == null || mc.interactionManager == null) {
            clearSwap();
            resetFallTracking();
            lockedTarget = null;
            cancelRotation();
            return;
        }

        // Keep the lock stable; only re-acquire when it dies or becomes invalid.
        if (autoTarget.get()) {
            if (lockedTarget == null || !isValidTarget(lockedTarget)) lockedTarget = findTarget();
        } else {
            lockedTarget = null;
        }

        if (elytraCooldown > 0) elytraCooldown--;
        updateElytraMacing();

        if (landingGrace > 0) landingGrace--;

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

    /** Red hitbox around whatever the module currently thinks you are aiming at. */
    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!showTarget.get() || lockedTarget == null || !lockedTarget.isAlive()) return;
        event.renderer.box(lockedTarget.getBoundingBox(), Color.RED, Color.RED, ShapeMode.Lines, 0);
    }

    // ── Elytra macing ──────────────────────────────────────────────────────────

    private void updateElytraMacing() {
        if (!elytraMacing.get() || !holdingRequiredItem()) {
            elytraEngaged = false;
            elytraTicks = 0;
            return;
        }

        if (!mc.player.isGliding()) {
            elytraEngaged = false;
            elytraTicks = 0;
            return;
        }

        if (elytraCooldown > 0 || rotatingTarget != null) return;

        Entity target = lockedTarget != null && isValidTarget(lockedTarget) ? lockedTarget : findTarget();
        if (target == null) {
            elytraEngaged = false;
            elytraTicks = 0;
            return;
        }

        if (!elytraEngaged) {
            // START_FALL_FLYING is a toggle at 1.21.11 - sending it while gliding
            // stops flight server-side (same trick Meteor's ElytraFly uses).
            mc.player.networkHandler.sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
            mc.player.setVelocity(0, 0, 0);
            mc.player.setGliding(false);
            lockedTarget = target;
            elytraEngaged = true;
            elytraTicks = 0;
            return;
        }

        elytraTicks++;
        // Give the fall a couple of ticks to build, then smash. Wait at most
        // 20 ticks so low-altitude attempts still land.
        if (elytraTicks >= 2 && (canSmash() || elytraTicks >= 20)) {
            elytraEngaged = false;
            elytraTicks = 0;
            elytraCooldown = 20;
            attackWithRotation(target);
        }
    }

    // ── Attack helpers ─────────────────────────────────────────────────────────

    private void attackWithRotation(Entity target) {
        Runnable attack = () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (!target.isAlive()) return;

            performSwap(target);
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
        };

        switch (rotationMode.get()) {
            case Smooth -> startSmoothRotation(target, attack);
            case Silent -> Rotations.rotate(Rotations.getYaw(target), Rotations.getPitch(target, Target.Body), 100, attack);
            case None -> attack.run();
        }
    }

    private void startSmoothRotation(Entity target, Runnable onDone) {
        if (mc.player == null) {
            if (onDone != null) onDone.run();
            return;
        }
        rotatingTarget = target;
        rotStartYaw = mc.player.getYaw();
        rotStartPitch = mc.player.getPitch();
        rotTargetYaw = (float) Rotations.getYaw(target);
        rotTargetPitch = (float) Rotations.getPitch(target, Target.Body);
        rotTicks = 0;
        rotDuration = Math.max(1, turnTicks.get());
        rotCallback = onDone;
    }

    private void cancelRotation() {
        rotatingTarget = null;
        rotCallback = null;
        rotTicks = 0;
    }

    private boolean holdingRequiredItem() {
        if (mc.player == null) return false;
        ItemStack stack = mc.player.getMainHandStack();
        if (stack.isEmpty()) return false;

        return switch (holdItem.get()) {
            case Any -> true;
            case Sword -> stack.isIn(ItemTags.SWORDS);
            case Mace -> stack.getItem() instanceof MaceItem;
            case Axe -> stack.isIn(ItemTags.AXES);
            case Spear -> stack.isIn(ItemTags.SPEARS);
            case Melee -> stack.isIn(ItemTags.SWORDS) || stack.isIn(ItemTags.AXES)
                || stack.isIn(ItemTags.SPEARS) || stack.getItem() instanceof MaceItem;
        };
    }

    private boolean isValidTarget(Entity entity) {
        return entity != null && entity != mc.player && entity != mc.getCameraEntity()
            && entity.isAlive() && !entity.isSpectator()
            && entities.get().contains(entity.getType());
    }

    /** Ray-versus-expanded-hitbox targeter ported from the 1.8.9 client. */
    private Entity findTarget() {
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        double range = targetRange.get();
        Vec3d end = start.add(look.multiply(range));

        Box searchBox = mc.player.getBoundingBox()
            .stretch(look.multiply(range))
            .expand(hitboxPadding.get() + 1.0);

        double cosLimit = Math.cos(Math.toRadians(targetAngle.get()));
        Entity best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (Entity entity : mc.world.getOtherEntities(mc.player, searchBox,
            e -> !e.isSpectator() && e.canHit() && entities.get().contains(e.getType()))) {
            if (!(entity instanceof LivingEntity living) || living.isDead()) continue;
            if (!throughWalls.get() && !PlayerUtils.canSeeEntity(entity)) continue;

            Vec3d to = entity.getBoundingBox().getCenter().subtract(start);
            double dist = to.length();
            if (dist > range || dist < 1.0E-6) continue;

            double cos = look.dotProduct(to.multiply(1.0 / dist));
            if (cos < cosLimit) continue;

            boolean rayHit = entity.getBoundingBox().expand(hitboxPadding.get()).raycast(start, end).isPresent();

            double score = switch (targetPriority.get()) {
                case Direction -> (rayHit ? 0.0 : 10.0) + (1.0 - cos) * 5.0 + dist * 0.1;
                case Distance -> dist + (rayHit ? 0.0 : 0.5);
                case Adaptive -> {
                    double fovNorm = (1.0 - cos) / Math.max(1.0E-6, 1.0 - cosLimit);
                    double distNorm = dist / range;
                    double healthNorm = living.getMaxHealth() > 0 ? living.getHealth() / living.getMaxHealth() : 0;
                    yield 0.4 * fovNorm + 0.3 * distNorm + 0.3 * healthNorm - (rayHit ? 0.5 : 0.0);
                }
            };

            if (score < bestScore) {
                bestScore = score;
                best = entity;
            }
        }
        return best;
    }

    // ── Swap / slam logic ──────────────────────────────────────────────────────

    private void performSwap(Entity target) {
        if (awaitingBack || mc.player == null) return;

        boolean slam = canSmash();
        int slot = findMaceSlot(slam);
        if (slot == -1 || slot == mc.player.getInventory().getSelectedSlot()) return;

        prevSlot = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slot, false)) {
            prevSlot = -1;
            return;
        }
        awaitingBack = true;
        backTimer = swapBackDelay.get();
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

    private boolean canSmash() {
        if (mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        if (landingGrace > 0) return true;
        if (mc.player.isOnGround()) return postLandingSlam.get() && peakFall > slamThreshold.get().floatValue();
        return mc.player.fallDistance > slamThreshold.get().floatValue();
    }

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
}
