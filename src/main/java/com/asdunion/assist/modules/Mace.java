package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Item;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.MaceItem;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class Mace extends Module {
    public enum TargetPriority {
        Direction,
        Distance,
        Adaptive
    }

    public enum RotationMode {
        Silent,
        Client,
        None
    }

    private enum ElytraState {
        Idle,
        Dropping,
        WaitingOutcome,
        Rescuing
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgPearl = settings.createGroup("Enderpearl TP Drop");

    private final Setting<Double> slamThreshold = sgGeneral.add(new DoubleSetting.Builder()
        .name("slam-threshold")
        .description("Minimum fall distance before a mace smash is possible (vanilla: 1.5 blocks).")
        .defaultValue(1.5)
        .min(0)
        .max(50)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Boolean> alwaysHit = sgGeneral.add(new BoolSetting.Builder()
        .name("always-hit")
        .description("While falling, a left click auto-aims with the KillAura targeter and hits the entity you are looking at.")
        .defaultValue(true)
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

    // ── Auto targeting / rotation ──────────────────────────────────────────────

    private final Setting<Boolean> autoTarget = sgTargeting.add(new BoolSetting.Builder()
        .name("auto-target")
        .description("If a click misses, pick the closest target near your crosshair, rotate to it, and hit it.")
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
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<Double> targetAngle = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-angle")
        .description("Maximum degrees away from your crosshair an entity can be. 70 matches the 1.8.9 client targeter.")
        .defaultValue(70)
        .min(5)
        .max(180)
        .sliderRange(5, 180)
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<Double> hitboxPadding = sgTargeting.add(new DoubleSetting.Builder()
        .name("hitbox-padding")
        .description("Extra blocks added around an entity's hitbox when testing the crosshair ray.")
        .defaultValue(0.15)
        .min(0)
        .max(1)
        .sliderRange(0, 1)
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<Boolean> throughWalls = sgTargeting.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Allow auto-targeting entities hidden behind blocks.")
        .defaultValue(false)
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<TargetPriority> targetPriority = sgTargeting.add(new EnumSetting.Builder<TargetPriority>()
        .name("target-priority")
        .description("How to choose between multiple candidates: closest to crosshair, closest distance, or weighted.")
        .defaultValue(TargetPriority.Direction)
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<RotationMode> rotationMode = sgTargeting.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("Silent rotates the server-facing camera only; Client also turns your view; None does not rotate.")
        .defaultValue(RotationMode.Silent)
        .visible(() -> autoTarget.get() || alwaysHit.get())
        .build()
    );

    private final Setting<Boolean> strafe = sgTargeting.add(new BoolSetting.Builder()
        .name("strafe")
        .description("Polar config: KillAura Strafe true. Rebuild movement from the rotation yaw so moving hits do not flag.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> strict = sgTargeting.add(new BoolSetting.Builder()
        .name("strict")
        .description("Polar config: KillAura Strict false. Keep off for the silent strafe correction.")
        .defaultValue(false)
        .visible(strafe::get)
        .build()
    );

    private final Setting<Boolean> elytraMacing = sgTargeting.add(new BoolSetting.Builder()
        .name("elytra-macing")
        .description("While gliding, auto stop flying, lock the nearest target and smash it with the mace - no click needed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> windChargeRescue = sgTargeting.add(new BoolSetting.Builder()
        .name("wind-charge-rescue")
        .description("If the elytra mace hit fails, throw a Wind Charge at the ground to cancel fall damage.")
        .defaultValue(true)
        .visible(elytraMacing::get)
        .build()
    );

    private final Setting<Integer> windChargeDelay = sgTargeting.add(new IntSetting.Builder()
        .name("wind-charge-delay")
        .description("Ticks to wait after a failed mace hit before throwing the rescue Wind Charge.")
        .defaultValue(4)
        .min(0)
        .max(20)
        .sliderRange(0, 20)
        .visible(() -> elytraMacing.get() && windChargeRescue.get())
        .build()
    );

    // ── Enderpearl TP drop ──────────────────────────────────────────────────────

    private final Setting<Keybind> pearlDropKey = sgPearl.add(new KeybindSetting.Builder()
        .name("enderpearl-tp-drop")
        .description("One-key pearl drop: throws a pearl at the entity you are looking at and auto-aims the wind charge. Manual pearl throws work too.")
        .defaultValue(Keybind.none())
        .action(this::triggerPearlDrop)
        .build()
    );

    private final Setting<Double> pearlDropHeight = sgPearl.add(new DoubleSetting.Builder()
        .name("intercept-height")
        .description("How many blocks above the target the wind charge should hit the pearl.")
        .defaultValue(4)
        .min(1)
        .max(20)
        .sliderRange(1, 12)
        .build()
    );

    private final Setting<Integer> windThrowDelay = sgPearl.add(new IntSetting.Builder()
        .name("wind-throw-delay")
        .description("Extra ticks to wait after solving. 0 = throw on the very next tick, which is what the aim assumes.")
        .defaultValue(0)
        .min(0)
        .max(10)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Double> blastOffset = sgPearl.add(new DoubleSetting.Builder()
        .name("blast-offset")
        .description("Aim this far below/behind the pearl so the blast pushes it instead of exploding at its center.")
        .defaultValue(1.5)
        .min(0)
        .max(5)
        .sliderRange(0, 4)
        .build()
    );

    private final Setting<Integer> windShots = sgPearl.add(new IntSetting.Builder()
        .name("wind-shots")
        .description("How many wind charges to throw with small angle variations. More = more reliable, costs more charges.")
        .defaultValue(1)
        .min(1)
        .max(4)
        .sliderRange(1, 4)
        .build()
    );

    private final Setting<Double> maxWindUpwardPitch = sgPearl.add(new DoubleSetting.Builder()
        .name("max-upward-pitch")
        .description("Most upward wind charge angle allowed. -90 (default) means no cap - steep upward throws are often required to catch the pearl early.")
        .defaultValue(-90)
        .min(-90)
        .max(45)
        .sliderRange(-45, 45)
        .build()
    );

    private final Setting<Boolean> pearlDebug = sgPearl.add(new BoolSetting.Builder()
        .name("pearl-debug-log")
        .description("Write the pearl drop decision chain to latest.log for debugging.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> observeTicks = sgPearl.add(new IntSetting.Builder()
        .name("observe-ticks")
        .description("Watch the pearl this many ticks before aiming. Uses its REAL measured drag/gravity and position.")
        .defaultValue(4)
        .min(0)
        .max(20)
        .sliderRange(0, 12)
        .build()
    );

    private final Set<Integer> seenPearls = new HashSet<>();
    private EnderPearlEntity observedPearl;
    private int trackedPearlId = -1;
    private int trackedWindId = -1;
    private boolean waitingForWind;
    private int highestWindId = -1;
    private int trackLogTimer;
    private int windSeenTicks;
    private final List<float[]> pendingWindShots = new ArrayList<>();
    private Entity pearlDropTarget;
    private Entity lookTarget;
    private int observeTicksLeft;
    private final List<Vec3d> pearlPositions = new ArrayList<>();
    private final List<Vec3d> pearlVelocities = new ArrayList<>();
    private float windYaw;
    private float windPitch;

    private boolean wasOnGround = true;
    private float peakFall;
    private int landingGrace;
    private int prevSlot = -1;
    private int backTimer;
    private boolean awaitingBack;

    private ElytraState elytraState = ElytraState.Idle;
    private Entity elytraTarget;
    private int elytraTicks;
    private int elytraCooldown;
    private boolean elytraAttackConfirmed;

    private float strafeYaw;
    private int strafeTicks;

    public Mace() {
        super(AsdUnionsAssist.CATEGORY, "mace",
            "Attribute-swaps to your best mace on attack and auto-targets missed clicks with a perfect rotation.");
    }

    @Override
    public void onDeactivate() {
        restoreOwnSlot();
        resetFallTracking();
        resetElytra();
        strafeTicks = 0;
        observedPearl = null;
        pearlDropTarget = null;
        lookTarget = null;
        pendingWindShots.clear();
    }

    @Override
    public void onActivate() {
        // Ignore pearls that were already flying when the module was enabled.
        seenPearls.clear();
        if (mc.player == null || mc.world == null) return;
        Box area = new Box(mc.player.getBlockPos()).expand(64);
        for (EnderPearlEntity pearl : mc.world.getEntitiesByClass(EnderPearlEntity.class, area,
            e -> e.getOwner() == mc.player)) {
            seenPearls.add(pearl.getId());
        }
        highestWindId = -1;
        for (WindChargeEntity wind : mc.world.getEntitiesByClass(WindChargeEntity.class, area,
            e -> e.getOwner() == mc.player)) {
            highestWindId = Math.max(highestWindId, wind.getId());
        }
    }

    private void armStrafe(float yaw) {
        if (!strafe.get() || rotationMode.get() != RotationMode.Silent) return;
        strafeYaw = yaw;
        strafeTicks = 1;
    }

    /**
     * Every left click. If the crosshair is already on a valid entity we let the
     * normal attack path run (AttackEntityEvent handles the swap). Otherwise we
     * find a target and queue the attack after the rotation packet has been sent.
     */
    @EventHandler(priority = EventPriority.HIGH)
    private void onDoAttack(DoAttackEvent event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        boolean falling = !mc.player.isOnGround()
            && (mc.player.getVelocity().y < 0 || mc.player.fallDistance > slamThreshold.get());
        if (!autoTarget.get() && !(alwaysHit.get() && falling)) return;

        if (mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())) return;

        Entity target = findTarget();
        if (target == null) return;

        // Cancel the vanilla attack - we issue our own at the target below.
        event.cancel();

        double yaw = Rotations.getYaw(target);
        double pitch = Rotations.getPitch(target, Target.Body);
        armStrafe((float) yaw);

        // Rotations runs this callback immediately after sending the rotation
        // packet, so the server already has the angles when we attack.
        Runnable attack = () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (!target.isAlive()) return;

            performSwap(target);
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
        };

        switch (rotationMode.get()) {
            case Silent -> Rotations.rotate(yaw, pitch, 100, attack);
            case Client -> {
                mc.player.setYaw((float) yaw);
                mc.player.setPitch((float) pitch);
                Rotations.rotate(yaw, pitch, 100, attack);
            }
            case None -> attack.run();
        }
    }

    /** Direct crosshair hits: swap only, the vanilla attack already lands. */
    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        Entity target = event.entity;
        if (!isValidTarget(target)) return;
        if (elytraState == ElytraState.WaitingOutcome && target == elytraTarget) {
            elytraAttackConfirmed = true;
        }
        performSwap(target);
    }

    /**
     * Port of FDPClient's Rotation.applyStrafeToPlayer (bestnub), driven by
     * RotationUtils.onStrafe with Polar's KillAura Strafe true / Strict false.
     */
    @EventHandler(priority = EventPriority.HIGH)
    private void onPlayerMove(PlayerMoveEvent event) {
        if (!strafe.get() || strafeTicks <= 0 || mc.player == null || event.movement == null) return;

        float diff = (float) Math.toRadians(mc.player.getYaw() - strafeYaw);

        var input = mc.player.input.playerInput;
        float forward = (input.forward() ? 1 : 0) - (input.backward() ? 1 : 0);
        float strafeInput = (input.right() ? 1 : 0) - (input.left() ? 1 : 0);

        float calcForward, calcStrafe;
        if (!strict.get()) {
            float f = forward / 0.98f;
            float s = strafeInput / 0.98f;
            float modifiedForward = (float) (Math.ceil(Math.abs(f)) * Math.signum(f));
            float modifiedStrafe = (float) (Math.ceil(Math.abs(s)) * Math.signum(s));

            calcForward = Math.round(modifiedForward * Math.cos(diff) + modifiedStrafe * Math.sin(diff));
            calcStrafe = Math.round(modifiedStrafe * Math.cos(diff) - modifiedForward * Math.sin(diff));

            float modifier = forward != 0f ? forward : strafeInput;
            calcForward *= Math.abs(modifier);
            calcStrafe *= Math.abs(modifier);
        } else {
            calcForward = forward;
            calcStrafe = strafeInput;
        }

        float d = calcStrafe * calcStrafe + calcForward * calcForward;
        if (d < 1.0E-4f) return;

        d = 0.98f / Math.max((float) Math.sqrt(d), 1f);
        calcStrafe *= d;
        calcForward *= d;

        double yawRad = Math.toRadians(strafeYaw);
        double sin = Math.sin(yawRad);
        double cos = Math.cos(yawRad);

        event.movement = new Vec3d(
            calcStrafe * cos - calcForward * sin,
            event.movement.y,
            calcForward * cos + calcStrafe * sin
        );
    }


    private void debug(String format, Object... args) {
        if (!pearlDebug.get()) return;
        MeteorClient.LOG.info("[PearlDrop] " + String.format(format, args));
    }

    /** One-key version: throw the pearl; the wind charge is handled on detection. */
    private void triggerPearlDrop() {
        if (mc.player == null || mc.world == null) return;

        Entity target = findPearlTarget();
        if (target == null) {
            warning("No target in view for the pearl drop.");
            return;
        }
        if (!InvUtils.findInHotbar(Items.ENDER_PEARL).found()) {
            warning("No enderpearl in hotbar.");
            return;
        }

        info("Pearl target: " + target.getName().getString());
        debug("keybind: target=%s at (%.1f, %.1f, %.1f)", target.getName().getString(),
            target.getX(), target.getY(), target.getZ());
        debug("keybind: throwing pearl");
        throwHotbarItem(Items.ENDER_PEARL);
    }

    /** Called once when one of our own pearls appears in the world. */
    private void onPearlThrown(EnderPearlEntity pearl) {
        Entity target = findPearlTarget(pearl);
        if (target == null) {
            warning("No target in view when the pearl was thrown.");
            return;
        }
        if (!InvUtils.findInHotbar(Items.WIND_CHARGE).found()) {
            warning("No wind charge in hotbar.");
            return;
        }

        trackedPearlId = pearl.getId();
        trackedWindId = -1;
        waitingForWind = false;
        windSeenTicks = 0;
        pendingWindShots.clear();
        debug("pearl detected: id=%d pos=%s vel=%s target=%s", pearl.getId(),
            pearl.getEntityPos(), pearl.getVelocity(), target.getName().getString());
        pearlDropTarget = target;
        observedPearl = pearl;
        pearlPositions.clear();
        pearlVelocities.clear();
        pearlPositions.add(pearl.getEntityPos());
        pearlVelocities.add(pearl.getVelocity());
        observeTicksLeft = observeTicks.get();

        debug("starting observation: ticks=%d", observeTicksLeft);
        if (observeTicksLeft <= 0) finishPearlObservation();
    }

    /** Watch the pearl fly so the aim is based on measured motion, not guessed physics. */
    private void updatePearlObservation() {
        if (observedPearl == null) return;

        if (!observedPearl.isAlive()) {
            debug("pearl died before aiming - abort");
            observedPearl = null;
            pearlDropTarget = null;
            return;
        }

        Vec3d currentPos = observedPearl.getEntityPos();
        Vec3d currentVel = observedPearl.getVelocity();
        // Detection and the first tick can report the same state. Storing it
        // twice drags the fitted gravity down to ~0.02 and aims far too high.
        if (pearlPositions.isEmpty() || !pearlPositions.get(pearlPositions.size() - 1).equals(currentPos)) {
            pearlPositions.add(currentPos);
            pearlVelocities.add(currentVel);
        }

        debug("sample: pos=%s vel=%s remaining=%d", currentPos,
            observedPearl.getVelocity(), observeTicksLeft - 1);
        if (--observeTicksLeft > 0) return;
        finishPearlObservation();
    }

    private void finishPearlObservation() {
        observedPearl = null;
        Entity target = pearlDropTarget;
        pearlDropTarget = null;
        if (target == null || mc.player == null) {
            debug("abort: no target or no player");
            return;
        }
        if (pearlPositions.isEmpty() || pearlVelocities.isEmpty()) {
            debug("abort: no position samples");
            return;
        }

        // With a single sample (observe-ticks = 0) fall back to vanilla values.
        // Fit drag from horizontal speeds, then gravity from vertical speeds.
        // Horizontal POSITION deltas give the exact drag. Velocity fields on
        // the client are interpolated, so fitting from them skews the result.
        double dragSum = 0;
        int pairs = 0;
        for (int i = 2; i < pearlPositions.size(); i++) {
            Vec3d a = pearlPositions.get(i - 2);
            Vec3d b = pearlPositions.get(i - 1);
            Vec3d c = pearlPositions.get(i);
            double before = Math.hypot(b.x - a.x, b.z - a.z);
            double after = Math.hypot(c.x - b.x, c.z - b.z);
            if (before > 1.0E-6) {
                dragSum += after / before;
                pairs++;
            }
        }
        double drag = pairs > 0 ? dragSum / pairs : 0.99;
        if (Math.abs(drag - 0.99) < 0.01) drag = 0.99;
        drag = Math.max(0.9, Math.min(1.0, drag));

        double gravitySum = 0;
        int gravityPairs = 0;
        for (int i = 1; i < pearlVelocities.size(); i++) {
            gravitySum += pearlVelocities.get(i - 1).y * drag - pearlVelocities.get(i).y;
            gravityPairs++;
        }
        double gravity = gravityPairs > 0 ? gravitySum / gravityPairs : 0.03;
        if (Math.abs(gravity - 0.03) < 0.01) gravity = 0.03;
        gravity = Math.max(0.0, Math.min(0.2, gravity));
        debug("fitted from %d samples: drag=%.5f gravity=%.5f", pearlVelocities.size(), drag, gravity);

        Vec3d origin = new Vec3d(mc.player.getX(), mc.player.getEyeY(), mc.player.getZ());
        Vec3d move = mc.player.getMovement();
        Vec3d inherited = new Vec3d(move.x, mc.player.isOnGround() ? 0 : move.y, move.z);
        Vec3d windOrigin = origin.add(inherited);
        debug("player movement added to wind charge: %s", inherited);
        Vec3d aim = target.getBoundingBox().getCenter().add(0, pearlDropHeight.get(), 0);
        double groundY = target.getEntityPos().y;
        Vec3d pos = pearlPositions.get(pearlPositions.size() - 1);
        Vec3d vel = pearlVelocities.get(pearlVelocities.size() - 1);
        double horizontalSpeed = Math.hypot(vel.x, vel.z);
        boolean verticalPearl = horizontalSpeed < 0.6 && vel.y > 0.4;

        Vec3d shotDirection = null;
        int flightTicks = 1;
        int throwDelay = 0;
        double bestScore = Double.POSITIVE_INFINITY;

        if (verticalPearl) {
            // Straight-up pearl: throw immediately and meet it just above us.
            debug("vertical pearl boost mode: throwing wind charge now");
            Vec3d predicted = pos.add(vel.multiply(3.0));
            Vec3d blastPoint = predicted.subtract(0, blastOffset.get(), 0);
            for (int m = 1; m <= 12; m++) {
                Vec3d required = blastPoint.subtract(windOrigin).subtract(inherited.multiply(m));
                double error = Math.abs(required.length() - 1.5 * m);
                if (error < bestScore) {
                    bestScore = error;
                    flightTicks = m;
                    shotDirection = required;
                }
            }
        } else {
            // Find the tick when the pearl passes directly above the target,
            // then time the charge so it arrives there at the same tick.
            double bestProximity = Double.POSITIVE_INFINITY;
            int arrivalTick = -1;
            Vec3d arrivalPos = null;
            Vec3d simPos = pos;
            Vec3d simVel = vel;
            for (int t = 1; t <= 90; t++) {
                simVel = simVel.multiply(drag).add(0, -gravity, 0);
                simPos = simPos.add(simVel);
                if (simPos.y < groundY) break;

                double horizontal = Math.hypot(simPos.x - aim.x, simPos.z - aim.z);
                double score = horizontal * 2.0 + Math.abs(simPos.y - aim.y);
                if (score < bestProximity) {
                    bestProximity = score;
                    arrivalTick = t;
                    arrivalPos = simPos;
                }
            }
            if (arrivalTick < 0) {
                debug("abort: pearl never reaches target height");
                return;
            }
            debug("pearl over target at tick %d: pos=%s proximity=%.2f", arrivalTick, arrivalPos, bestProximity);

            Vec3d blastAim = aim.subtract(0, blastOffset.get(), 0);
            for (int m = 1; m <= 60; m++) {
                Vec3d required = blastAim.subtract(windOrigin).subtract(inherited.multiply(m));
                double error = Math.abs(required.length() - 1.5 * m);
                if (error < bestScore) {
                    bestScore = error;
                    flightTicks = m;
                    shotDirection = required;
                }
            }
            // Throw as late as possible while still arriving with the pearl.
            throwDelay = Math.max(0, arrivalTick - flightTicks);
        }

        if (shotDirection == null || shotDirection.length() < 1.0E-6) {
            debug("abort: zero-length wind aim");
            return;
        }
        debug("wind flight=%d ticks, intercept score=%.2f", flightTicks, bestScore);

        windYaw = (float) Math.toDegrees(Math.atan2(-shotDirection.x, shotDirection.z));
        windPitch = (float) -Math.toDegrees(Math.asin(
            Math.max(-1, Math.min(1, shotDirection.y / shotDirection.length()))));
        windPitch = Math.max(windPitch, maxWindUpwardPitch.get().floatValue());

        debug("aim solved: yaw=%.2f pitch=%.2f (cap %.2f)", windYaw, windPitch,
            maxWindUpwardPitch.get());
        pendingWindShots.add(new float[] { windYaw, windPitch, throwDelay + 1 });
        debug("queued wind shot at +%d ticks", throwDelay + 1);
        debug("throw origin: pos=%s yaw=%.2f pitch=%.2f", mc.player.getEntityPos(),
            mc.player.getYaw(), mc.player.getPitch());
    }

    /** Watches for a pearl we throw ourselves; no mixin needed. */
    private void detectPearlThrow() {
        if (mc.player == null || mc.world == null) return;

        Box area = new Box(mc.player.getBlockPos()).expand(64);
        Set<Integer> current = new HashSet<>();
        for (EnderPearlEntity pearl : mc.world.getEntitiesByClass(EnderPearlEntity.class, area,
            e -> e.getOwner() == mc.player)) {
            current.add(pearl.getId());
            if (!seenPearls.contains(pearl.getId())) onPearlThrown(pearl);
        }
        seenPearls.clear();
        seenPearls.addAll(current);
    }

    /** Log the real distance between our pearl and wind charge each few ticks. */
    private void trackProjectiles() {
        if (!pearlDebug.get() || mc.world == null || mc.player == null) return;
        if (trackedPearlId < 0) return;

        Box area = new Box(mc.player.getBlockPos()).expand(128);
        EnderPearlEntity pearl = null;
        WindChargeEntity wind = null;
        int newestWindId = highestWindId;
        for (net.minecraft.entity.Entity e : mc.world.getEntitiesByClass(net.minecraft.entity.Entity.class,
            area, entity -> true)) {
            if (e.getId() == trackedPearlId && e instanceof EnderPearlEntity p) pearl = p;
            if (e instanceof WindChargeEntity w && w.getOwner() == mc.player && w.getId() > newestWindId) {
                newestWindId = w.getId();
            }
            if (e.getId() == trackedWindId && e instanceof WindChargeEntity w2) wind = w2;
        }

        if (waitingForWind && newestWindId > highestWindId) {
            trackedWindId = newestWindId;
            highestWindId = newestWindId;
            waitingForWind = false;
            windSeenTicks = 0;
            debug("tracking wind id=%d", trackedWindId);
            for (net.minecraft.entity.Entity e2 : mc.world.getEntitiesByClass(net.minecraft.entity.Entity.class,
                area, entity -> true)) {
                if (e2.getId() == trackedWindId && e2 instanceof WindChargeEntity w) {
                    debug("wind first seen: pos=%s vel=%s", w.getEntityPos(), w.getVelocity());
                }
            }
        }

        if (pearl == null) {
            debug("pearl gone (teleported/hit) wind=%s", wind == null ? "gone" : "still flying");
            trackedPearlId = -1;
            waitingForWind = false;
            return;
        }

        if (++trackLogTimer % 3 == 0) {
            debug("pearl actual: pos=%s vel=%s", pearl.getEntityPos(), pearl.getVelocity());
        }

        if (wind == null) {
            if (trackedWindId >= 0 && !waitingForWind) {
                debug("wind gone before pearl: pearl pos=%s", pearl.getEntityPos());
                trackedWindId = -1;
            }
            return; // still waiting for the spawn packet is normal
        }

        debug("wind flight tick %d: pos=%s vel=%s", ++windSeenTicks,
            wind.getEntityPos(), wind.getVelocity());
        if (trackLogTimer % 3 == 0) {
            debug("separation: %.2f blocks (pearl=%s wind=%s)",
                pearl.getEntityPos().distanceTo(wind.getEntityPos()),
                pearl.getEntityPos(), wind.getEntityPos());
        }
    }

    /** Set the rotation for the item use, then restore it immediately. */
    private void throwWindCharge(float yaw, float pitch) {
        if (mc.player == null || mc.player.networkHandler == null) return;
        debug("wind throw using yaw=%.2f pitch=%.2f", yaw, pitch);

        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
            yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));

        throwHotbarItem(Items.WIND_CHARGE);

        // Restore the view so the player is not left looking somewhere else.
        mc.player.setYaw(oldYaw);
        mc.player.setPitch(oldPitch);
    }

    private void throwHotbarItem(Item item) {
        if (mc.player == null || mc.interactionManager == null) {
            debug("throw abort: no player or interaction manager");
            return;
        }
        var found = InvUtils.findInHotbar(item);
        if (!found.found()) {
            debug("throw abort: no %s in hotbar", item.getName().getString());
            return;
        }

        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(found.slot(), false)) {
            debug("throw abort: swap failed for slot %d", found.slot());
            return;
        }
        debug("throw: %s from slot %d (previous %d)", item.getName().getString(), found.slot(), previous);
        var result = mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        debug("throw result: %s", result);
        InvUtils.swap(previous, false);

        // The client receives the spawn packet a tick later, so wait for it.
        waitingForWind = true;
        debug("waiting for wind entity spawn");
    }

    private boolean isValidTarget(Entity entity) {
        return entity != null && entity != mc.player && entity != mc.getCameraEntity()
            && entity.isAlive() && !entity.isSpectator()
            && entities.get().contains(entity.getType());
    }

    /**
     * Port of the 1.8.9 client's KillAuraTargeter: cast a ray along the current
     * look direction, test it against expanded entity hitboxes, gate by angle /
     * range / visibility, then rank the survivors.
     */
    private Entity findTarget() {
        return findTarget(targetRange.get(), targetAngle.get(), false);
    }

    /** The exact KillAura targeter result (what we are actually aiming at). */
    private Entity findPearlTarget() {
        Entity looked = findTarget();
        if (looked != null) return looked;
        return lookTarget != null && lookTarget.isAlive() ? lookTarget : null;
    }

    /**
     * Use the KillAura targeter, then cross-check against the pearl's real
     * flight path: of all valid entities, pick the one the pearl actually
     * flies toward. If the looked-at entity is also near that path, keep it.
     */
    private Entity findPearlTarget(EnderPearlEntity pearl) {
        if (mc.player == null || mc.world == null) return null;

        Entity looked = findTarget();

        Vec3d pos = pearl.getEntityPos();
        Vec3d vel = pearl.getVelocity();
        double drag = 0.99;
        double gravity = 0.03;
        java.util.List<Vec3d> path = new java.util.ArrayList<>();
        for (int i = 0; i < 90; i++) {
            vel = vel.multiply(drag).add(0, -gravity, 0);
            pos = pos.add(vel);
            path.add(pos);
            if (pos.y < mc.player.getY() - 3) break;
        }

        Vec3d pearlStart = pearl.getEntityPos();
        Vec3d pearlDirection = pearl.getVelocity().normalize();

        Entity best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Entity entity : mc.world.getEntities()) {
            if (!isValidTarget(entity)) continue;
            Vec3d center = entity.getBoundingBox().getCenter();
            // Only consider targets in front of the pearl's flight direction.
            if (center.subtract(pearlStart).dotProduct(pearlDirection) <= 0) continue;
            double closest = Double.POSITIVE_INFINITY;
            for (Vec3d point : path) {
                double d = point.distanceTo(center);
                if (d < closest) closest = d;
            }
            if (closest < bestDist) {
                bestDist = closest;
                best = entity;
            }
        }

        if (looked != null) {
            Vec3d lookedCenter = looked.getBoundingBox().getCenter();
            double lookedDist = Double.POSITIVE_INFINITY;
            for (Vec3d point : path) {
                double d = point.distanceTo(lookedCenter);
                if (d < lookedDist) lookedDist = d;
            }
            // Prefer the entity we are looking at if its close to the path.
            if (lookedDist <= bestDist + 4.0) return looked;
        }

        if (best != null && bestDist < 10.0) return best;
        return looked;
    }

    private Entity findTarget(double range, double angleDegrees, boolean preferPlayers) {
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(range));

        Box searchBox = mc.player.getBoundingBox()
            .stretch(look.multiply(range))
            .expand(hitboxPadding.get() + 1.0);

        double cosLimit = Math.cos(Math.toRadians(angleDegrees));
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

            if (preferPlayers && entity instanceof PlayerEntity) score -= 100.0;

            if (score < bestScore) {
                bestScore = score;
                best = entity;
            }
        }

        return best;
    }

    // ── Swap lifecycle ────────────────────────────────────────────────────────

    private void performSwap(Entity target) {
        if (awaitingBack || mc.player == null) return;

        boolean slam = canSmash();
        int slot = findMaceSlot(slam);
        if (slot == -1 || slot == mc.player.getInventory().getSelectedSlot()) return;

        // Track the slot ourselves: Meteor's static InvUtils.previousSlot is
        // shared with its own AttributeSwap module.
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
        if (mc.player == null || mc.interactionManager == null) {
            clearSwap();
            resetFallTracking();
            return;
        }

        if (strafeTicks > 0) strafeTicks--;

        // Remember exactly what the player is aiming at, every tick.
        if (isActive() && mc.player != null) {
            Entity seen = findPearlTarget();
            if (seen != null) lookTarget = seen;
            else if (lookTarget != null && !lookTarget.isAlive()) lookTarget = null;
        }

        detectPearlThrow();
        updatePearlObservation();
        trackProjectiles();

        for (int i = pendingWindShots.size() - 1; i >= 0; i--) {
            float[] shot = pendingWindShots.get(i);
            if (--shot[2] > 0) continue;
            pendingWindShots.remove(i);
            armStrafe(shot[0]);
            throwWindCharge(shot[0], shot[1]);
        }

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

    // ── Elytra macing ─────────────────────────────────────────────────────────

    private void updateElytraMacing() {
        if (elytraCooldown > 0) elytraCooldown--;

        if (!elytraMacing.get() || mc.world == null) {
            resetElytra();
            return;
        }

        switch (elytraState) {
            case Idle -> {
                if (!mc.player.isGliding() || elytraCooldown > 0) return;

                Entity target = findTarget();
                if (target == null) return;

                // START_FALL_FLYING is a toggle at 1.21.11: sending it while
                // gliding stops flight server-side (Meteor's ElytraFly does this).
                mc.player.networkHandler.sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
                mc.player.setVelocity(0, 0, 0);

                elytraTarget = target;
                elytraState = ElytraState.Dropping;
                elytraTicks = 0;
            }
            case Dropping -> {
                elytraTicks++;
                if (elytraTarget == null || !elytraTarget.isAlive()) {
                    resetElytra();
                    return;
                }
                // Smash as soon as the fall is high enough, but don't wait
                // forever if we are too low to build fall distance.
                if (canSmash() || elytraTicks >= 20) {
                    elytraAttackConfirmed = false;
                    elytraTicks = 0;
                    elytraState = ElytraState.WaitingOutcome;
                    strikeTarget(elytraTarget);
                }
            }
            case WaitingOutcome -> {
                elytraTicks++;
                if (elytraAttackConfirmed) {
                    finishElytra();
                    return;
                }
                if (elytraTicks >= windChargeDelay.get()) {
                    if (windChargeRescue.get() && !mc.player.isOnGround() && mc.player.fallDistance > 2) {
                        throwWindChargeAtGround();
                        elytraTicks = 0;
                        elytraState = ElytraState.Rescuing;
                    } else {
                        finishElytra();
                    }
                }
            }
            case Rescuing -> {
                elytraTicks++;
                if (mc.player.isOnGround() || elytraTicks > 40) finishElytra();
            }
        }
    }

    /** Same rotation + callback + swap + attack sequence as a normal click. */
    private void strikeTarget(Entity target) {
        double yaw = Rotations.getYaw(target);
        double pitch = Rotations.getPitch(target, Target.Body);
        armStrafe((float) yaw);

        Runnable attack = () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (!target.isAlive()) return;
            performSwap(target);
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
        };

        switch (rotationMode.get()) {
            case Silent -> Rotations.rotate(yaw, pitch, 100, attack);
            case Client -> {
                mc.player.setYaw((float) yaw);
                mc.player.setPitch((float) pitch);
                Rotations.rotate(yaw, pitch, 100, attack);
            }
            case None -> attack.run();
        }
    }

    /** Meteor NoFall-style wind charge throw: aim at the ground below and use it. */
    private void throwWindChargeAtGround() {
        var wind = InvUtils.findInHotbar(Items.WIND_CHARGE);
        if (!wind.found()) return;

        BlockPos ground = mc.player.getBlockPos().down();
        Rotations.rotate(Rotations.getYaw(ground), Rotations.getPitch(ground), 10, true, () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (wind.isOffhand()) {
                mc.interactionManager.interactItem(mc.player, Hand.OFF_HAND);
            } else {
                InvUtils.swap(wind.slot(), true);
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                InvUtils.swapBack();
            }
        });
    }

    private void finishElytra() {
        resetElytra();
        elytraCooldown = 30;
    }

    private void resetElytra() {
        elytraState = ElytraState.Idle;
        elytraTarget = null;
        elytraTicks = 0;
        elytraAttackConfirmed = false;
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

    // ── Smash detection & mace selection ──────────────────────────────────────

    private boolean canSmash() {
        if (mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        if (landingGrace > 0) return true;
        if (mc.player.isOnGround()) {
            return postLandingSlam.get() && peakFall > slamThreshold.get().floatValue();
        }
        return mc.player.fallDistance > slamThreshold.get().floatValue();
    }

    /**
     * Smash hits score DENSITY only so any Density mace beats any Breach mace,
     * picking the highest level. Ground hits do the same with BREACH.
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
