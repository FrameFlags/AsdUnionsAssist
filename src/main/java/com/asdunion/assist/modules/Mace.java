package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import com.asdunion.assist.utils.FriendManager;
import com.asdunion.assist.utils.WebHitbox;
import com.asdunion.spearaddon.Spear;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.entity.player.DoAttackEvent;
import meteordevelopment.meteorclient.events.meteor.KeyEvent;
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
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
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import org.lwjgl.glfw.GLFW;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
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
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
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

    public enum AimMode {
        General,
        Center,
        Exposed
    }

    public enum HoldItem {
        Any,
        Sword,
        Mace,
        Axe,
        Spear,
        Melee
    }

    private enum ElytraState {
        Idle,
        Dropping,
        Diving,
        WaitingOutcome,
        Relaunching,
        Rescuing
    }

    private enum ElytraHitMode { AttributeSwap, DensitySpam }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgBreach = settings.createGroup("Breach");
    private final SettingGroup sgAutoSlam = settings.createGroup("Auto Slam");
    private final SettingGroup sgDensity = settings.createGroup("Density");
    private final SettingGroup sgDoublePop = settings.createGroup("Spear Mace Double Pop");
    private final SettingGroup sgElytra = settings.createGroup("Elytra Macing");
    private final SettingGroup sgFalling = settings.createGroup("Falling Spam");
    private final SettingGroup sgRotations = settings.createGroup("Rotations (Polar KillAura)");

    private final Setting<Boolean> doublePopEnabled = sgDoublePop.add(new BoolSetting.Builder()
        .name("double-pop")
        .description("Automatically try the spear charge -> same-tick mace double pop when falling at a target with a spear and mace in the hotbar.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> doublePopCooldown = sgDoublePop.add(new IntSetting.Builder()
        .name("double-pop-cooldown")
        .description("Ticks to wait between automatic double-pop attempts.")
        .defaultValue(60)
        .min(10)
        .max(300)
        .build()
    );

    private final Setting<Double> doublePopRange = sgDoublePop.add(new DoubleSetting.Builder()
        .name("double-pop-range")
        .description("Max distance to the target for the double-pop sequence (spear reach is 4.5).")
        .defaultValue(3.2)
        .min(2)
        .max(8)
        .sliderRange(2, 6)
        .build()
    );

    private final Setting<Integer> doublePopTimeout = sgDoublePop.add(new IntSetting.Builder()
        .name("double-pop-timeout")
        .description("Ticks to wait for the spear charge hit before aborting.")
        .defaultValue(40)
        .min(10)
        .max(120)
        .build()
    );

    private final Setting<Boolean> polarRotations = sgRotations.add(new BoolSetting.Builder()
        .name("rotations")
        .description("Polar KillAura: use the same smooth rotation pipeline instead of snapping instantly.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> applyServerSide = sgRotations.add(new BoolSetting.Builder()
        .name("apply-server-side")
        .description("Polar KillAura ApplyServerSide: send the smoothed rotation to the server.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> simulateShortStop = sgRotations.add(new BoolSetting.Builder()
        .name("simulate-short-stop")
        .description("Polar KillAura SimulateShortStop: briefly pause rotations to mimic a short stop.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> keepRotation = sgRotations.add(new BoolSetting.Builder()
        .name("keep-rotation")
        .description("Polar KillAura KeepRotation: keep the final rotation for reset-ticks after the hit.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> resetTicks = sgRotations.add(new IntSetting.Builder()
        .name("reset-ticks")
        .description("Polar KillAura ResetTicks: ticks to hold the final rotation.")
        .defaultValue(3)
        .min(1)
        .max(20)
        .sliderRange(1, 20)
        .build()
    );

    private final Setting<Boolean> legitimize = sgRotations.add(new BoolSetting.Builder()
        .name("legitimize")
        .description("Polar KillAura Legitimize: keep turn speeds inside human-plausible limits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> horizontalMin = sgRotations.add(new DoubleSetting.Builder()
        .name("horizontal-angle-change-min")
        .description("Minimum degrees per tick for gradual combat rotation.")
        .defaultValue(12.0)
        .min(1)
        .max(180)
        .sliderRange(1, 180)
        .build()
    );

    private final Setting<Double> horizontalMax = sgRotations.add(new DoubleSetting.Builder()
        .name("horizontal-angle-change-max")
        .description("Maximum degrees per tick for gradual combat rotation.")
        .defaultValue(22.0)
        .min(1)
        .max(180)
        .sliderRange(1, 180)
        .build()
    );

    private final Setting<Double> verticalMin = sgRotations.add(new DoubleSetting.Builder()
        .name("vertical-angle-change-min")
        .description("Minimum vertical degrees per tick for gradual combat rotation.")
        .defaultValue(10.0)
        .min(1)
        .max(180)
        .sliderRange(1, 180)
        .build()
    );

    private final Setting<Double> verticalMax = sgRotations.add(new DoubleSetting.Builder()
        .name("vertical-angle-change-max")
        .description("Maximum vertical degrees per tick for gradual combat rotation.")
        .defaultValue(18.0)
        .min(1)
        .max(180)
        .sliderRange(1, 180)
        .build()
    );

    private final Setting<Double> angleResetDifference = sgRotations.add(new DoubleSetting.Builder()
        .name("angle-reset-difference")
        .description("Polar KillAura AngleResetDifference: finish rotating when within this many degrees.")
        .defaultValue(2.0)
        .min(0.1)
        .max(180)
        .sliderRange(0.1, 45)
        .build()
    );

    private final Setting<Double> minRotationDifference = sgRotations.add(new DoubleSetting.Builder()
        .name("min-rotation-difference")
        .description("Polar KillAura MinRotationDifference: ignore micro-rotations below this angle.")
        .defaultValue(1.0)
        .min(0)
        .max(20)
        .sliderRange(0, 20)
        .build()
    );

    private final Setting<MinRotationResetTiming> minRotationTiming = sgRotations.add(new EnumSetting.Builder<MinRotationResetTiming>()
        .name("min-rotation-reset-timing")
        .description("Polar KillAura MinRotationDifferenceResetTiming.")
        .defaultValue(MinRotationResetTiming.OnSlowDown)
        .build()
    );

    private final Setting<Boolean> fallSpam = sgFalling.add(new BoolSetting.Builder()
        .name("fall-spam")
        .description("Spam extra mace clicks while falling fast so a laggy server still registers the attribute-swap hit.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> fallSpamClicks = sgFalling.add(new IntSetting.Builder()
        .name("spam-clicks")
        .description("Extra attacks to send after the first slam swing.")
        .defaultValue(3)
        .min(0).max(10).sliderRange(0, 10)
        .build()
    );

    private final Setting<Double> fallSpamSpeed = sgFalling.add(new DoubleSetting.Builder()
        .name("spam-speed")
        .description("Minimum downward speed (blocks/sec) before spam clicks are used.")
        .defaultValue(12.0)
        .min(0).max(40).sliderRange(0, 30)
        .build()
    );

    private final Setting<Integer> fallSpamDelay = sgFalling.add(new IntSetting.Builder()
        .name("spam-delay")
        .description("Ticks between spam clicks.")
        .defaultValue(1)
        .min(0).max(10).sliderRange(0, 5)
        .build()
    );

    private final Setting<Boolean> maceSpamFallback = sgFalling.add(new BoolSetting.Builder()
        .name("mace-spam-fallback")
        .description("At a deep enough fall, hold a mace and spam clicks instead of waiting for the perfect attribute swap.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Double> maceSpamHeight = sgFalling.add(new DoubleSetting.Builder()
        .name("mace-spam-height")
        .description("Fall distance in blocks before the mace spam fallback takes over.")
        .defaultValue(20.0)
        .min(0).max(50).sliderRange(0, 20)
        .build()
    );

    private final Setting<Integer> maceSpamDelay = sgFalling.add(new IntSetting.Builder()
        .name("mace-spam-delay")
        .description("Ticks between spam clicks in the fallback.")
        .defaultValue(1)
        .min(0).max(10).sliderRange(0, 5)
        .build()
    );

    private final Setting<Boolean> preFire = sgFalling.add(new BoolSetting.Builder()
        .name("mace-pre-fire")
        .description("Start attack attempts shortly before the target is actually in mace range.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> preFireTicks = sgFalling.add(new IntSetting.Builder()
        .name("mace-pre-fire-ticks")
        .description("How many ticks early to begin pre-fire attack attempts.")
        .defaultValue(2)
        .min(0).max(4).sliderRange(0, 4)
        .build()
    );

    private final Setting<HoldItem> holdItem = sgGeneral.add(new EnumSetting.Builder<HoldItem>()
        .name("requires-holding")
        .description("Only swap/auto-aim while holding this item type. Sword by default; Any always runs.")
        .defaultValue(HoldItem.Sword)
        .build()
    );

    private final Setting<Double> slamThreshold = sgGeneral.add(new DoubleSetting.Builder()
        .name("slam-threshold")
        .description("Minimum fall distance before a mace smash is possible (vanilla: 1.5 blocks).")
        .defaultValue(1.5)
        .min(0)
        .max(50)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Boolean> autoSlam = sgAutoSlam.add(new BoolSetting.Builder()
        .name("auto-slam")
        .description("Automatically acquire targets and deliver mace slams whenever possible without clicking.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> hitDebug = sgGeneral.add(new BoolSetting.Builder()
        .name("hit-debug")
        .description("Log exactly why an automatic mace hit is not delivered.")
        .defaultValue(true)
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
        .description("Swap to a Breach mace for grounded attacks. OFF = never swap for Breach.")
        .defaultValue(false)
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
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> postLandingTicks = sgGeneral.add(new IntSetting.Builder()
        .name("post-landing-ticks")
        .description("How many ticks after landing to still use the slam mace. Raise this if the swap fires too early on a laggy connection.")
        .defaultValue(5)
        .min(0)
        .max(20)
        .sliderRange(0, 20)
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
        .defaultValue(3.2)
        .min(1)
        .max(12)
        .sliderRange(1, 8)
        .build()
    );

    private final Setting<Double> targetAngle = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-angle")
        .description("Maximum degrees away from your crosshair an entity can be. 70 matches the 1.8.9 client targeter.")
        .defaultValue(70)
        .min(5)
        .max(180)
        .sliderRange(5, 180)
        .build()
    );

    private final Setting<Double> hitboxPadding = sgTargeting.add(new DoubleSetting.Builder()
        .name("hitbox-padding")
        .description("Extra blocks added around an entity's hitbox when testing the crosshair ray.")
        .defaultValue(0.15)
        .min(0)
        .max(1)
        .sliderRange(0, 1)
        .build()
    );

    private final Setting<Boolean> throughWalls = sgTargeting.add(new BoolSetting.Builder()
        .name("through-walls")
        .description("Allow auto-targeting entities hidden behind blocks.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> respectWebs = sgTargeting.add(new BoolSetting.Builder()
        .name("respect-webs")
        .description("Never hit an entity whose hitbox is fully enclosed in cobweb; partial webs require a clear ray to an exposed part.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> webExposureMin = sgTargeting.add(new DoubleSetting.Builder()
        .name("web-exposure-min")
        .description("Minimum percent of the hitbox that must be outside cobweb before Mace will hit it. 6% or less is skipped.")
        .defaultValue(6.0)
        .min(0)
        .max(100)
        .sliderRange(0, 25)
        .build()
    );

    private final Setting<Boolean> requireFallForWebHit = sgTargeting.add(new BoolSetting.Builder()
        .name("require-fall-for-web-hit")
        .description("Require slam fall distance for SLAM hits on partially webbed entities. Ground/breach hits are unaffected.")
        .defaultValue(true)
        .build()
    );

    private final Setting<TargetPriority> targetPriority = sgTargeting.add(new EnumSetting.Builder<TargetPriority>()
        .name("target-priority")
        .description("How to choose between multiple candidates: closest to crosshair, closest distance, or weighted.")
        .defaultValue(TargetPriority.Direction)
        .build()
    );

    private final Setting<Boolean> autoPearlTp = sgTargeting.add(new BoolSetting.Builder()
        .name("auto-pearl-tp")
        .description("Allow the Auto Pearl TP trigger to teleport you up when a player appears above you.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> slamOnHeight = sgAutoSlam.add(new BoolSetting.Builder()
        .name("slam-on-height")
        .description("Do not aim on click. Lock the KillAura look target and slam it when fall height is reached; clicks only swap.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> highlightSlamTarget = sgAutoSlam.add(new BoolSetting.Builder()
        .name("highlight-slam-target")
        .description("Draw a red outline around the entity the KillAura targeter has locked for the slam.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> autoBreach = sgBreach.add(new BoolSetting.Builder()
        .name("auto-breach")
        .description("Automatically swap to the Breach mace and hit when a target is in Breach reach. Independent of Auto Slam.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> breachAimAssist = sgBreach.add(new BoolSetting.Builder()
        .name("aim-assist")
        .description("Ground hits: rotate onto the KillAura target in vanilla range if the swing would miss, then hit with the Breach mace.")
        .defaultValue(false)
        .build()
    );

    private final Setting<RotationMode> breachRotation = sgBreach.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("Breach aim assist rotation. Client turns your view; Silent only changes the server-facing angle.")
        .defaultValue(RotationMode.Client)
        .build()
    );

    private final Setting<Double> breachReach = sgBreach.add(new DoubleSetting.Builder()
        .name("reach")
        .description("Maximum vanilla hit range for the Breach aim assist.")
        .defaultValue(3.0)
        .min(1.0)
        .max(6.0)
        .sliderRange(1.0, 5.0)
        .build()
    );

    private final Setting<Boolean> densityAimAssist = sgDensity.add(new BoolSetting.Builder()
        .name("aim-assist")
        .description("Slam hits: rotate onto the KillAura target in vanilla range if the swing would miss, then smash with the Density mace.")
        .defaultValue(true)
        .build()
    );

    private final Setting<RotationMode> densityRotation = sgDensity.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("Density aim assist rotation. Client turns your view; Silent only changes the server-facing angle.")
        .defaultValue(RotationMode.Client)
        .build()
    );

    private final Setting<Double> densityReach = sgDensity.add(new DoubleSetting.Builder()
        .name("reach")
        .description("Maximum vanilla hit range for the Density aim assist.")
        .defaultValue(3.0)
        .min(1.0)
        .max(6.0)
        .sliderRange(1.0, 5.0)
        .build()
    );

    private final Setting<RotationMode> rotationMode = sgTargeting.add(new EnumSetting.Builder<RotationMode>()
        .name("rotation-mode")
        .description("Silent rotates the server-facing camera only; Client also turns your view; None does not rotate.")
        .defaultValue(RotationMode.Silent)
        .build()
    );

    private final Setting<Double> targeterRange = sgAutoSlam.add(new DoubleSetting.Builder()
        .name("targeter-range")
        .description("Effective acquisition radius for the KillAura-style targeter (loaded entities only).")
        .defaultValue(256.0)
        .min(16).max(512).sliderRange(32, 256)
        .build()
    );

    private final Setting<Double> targeterActivationRange = sgAutoSlam.add(new DoubleSetting.Builder()
        .name("targeter-activation-range")
        .description("Distance at which auto-slam starts rotating and attacking the acquired target.")
        .defaultValue(5.0)
        .min(1).max(32).sliderRange(1, 16)
        .build()
    );

    private final Setting<AimMode> aimMode = sgTargeting.add(new EnumSetting.Builder<AimMode>()
        .name("mace-aim-mode")
        .description("General aims near the target hitbox instead of always centering; Exposed keeps the cobweb-aware point.")
        .defaultValue(AimMode.General)
        .build()
    );

    private final Setting<Double> aimRandomness = sgTargeting.add(new DoubleSetting.Builder()
        .name("mace-aim-randomness")
        .description("How far the general aim point can drift from the hitbox center (0 = center).")
        .defaultValue(0.35)
        .min(0).max(1).sliderRange(0, 1)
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
        .build()
    );

    private final Setting<Boolean> elytraMacing = sgElytra.add(new BoolSetting.Builder()
        .name("elytra-macing")
        .description("While gliding, auto stop flying, lock the nearest target and smash it with the mace - no click needed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> elytraAutoHit = sgElytra.add(new BoolSetting.Builder()
        .name("elytra-auto-hit")
        .description("Automatically deliver the mace strike during an elytra dive (no click required).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> elytraChestplateSwap = sgElytra.add(new BoolSetting.Builder()
        .name("elytra-chestplate-swap")
        .description("At the slam point equip a chestplate to stop gliding, hit, then re-equip the elytra and cancel fall damage.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> windChargeRescue = sgElytra.add(new BoolSetting.Builder()
        .name("wind-charge-rescue")
        .description("If the elytra mace hit fails, throw a Wind Charge at the ground to cancel fall damage.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> windChargeDelay = sgElytra.add(new IntSetting.Builder()
        .name("wind-charge-delay")
        .description("Ticks to wait after a failed mace hit before throwing the rescue Wind Charge.")
        .defaultValue(4)
        .min(0)
        .max(20)
        .sliderRange(0, 20)
        .build()
    );

    private final Setting<Boolean> elytraRockets = sgElytra.add(new BoolSetting.Builder()
        .name("rockets")
        .description("Fire fireworks while diving so you build enough downward speed for the slam.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> rocketDelay = sgElytra.add(new IntSetting.Builder()
        .name("rocket-delay")
        .description("Ticks between rocket uses while diving.")
        .defaultValue(4)
        .min(1).max(40).sliderRange(1, 20)
        .build()
    );

    private final Setting<Double> diveSpeed = sgElytra.add(new DoubleSetting.Builder()
        .name("dive-speed")
        .description("Vertical separation from the target needed before dropping the elytra.")
        .defaultValue(6.0)
        .min(0).max(40).sliderRange(0, 30)
        .build()
    );

    private final Setting<Boolean> elytraCrosshairOnly = sgElytra.add(new BoolSetting.Builder()
        .name("crosshair-only")
        .description("Only dive at the entity you are actually looking at.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> instantUnequip = sgElytra.add(new BoolSetting.Builder()
        .name("instant-unequip")
        .description("Unequip the elytra on the client immediately and send the server packet without waiting for its ack.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> elytraAttributeSwap = sgElytra.add(new BoolSetting.Builder()
        .name("attribute-swap")
        .description("In AttributeSwap mode, swap to the mace on the same tick as the attack.")
        .defaultValue(true)
        .build()
    );

    private final Setting<ElytraHitMode> elytraHitMode = sgElytra.add(new EnumSetting.Builder<ElytraHitMode>()
        .name("elytra-hit-mode")
        .description("DensitySpam (default) holds a Density mace before the fall. AttributeSwap swaps at impact and is weaker.")
        .defaultValue(ElytraHitMode.DensitySpam)
        .build()
    );

    private final Setting<Integer> elytraSpamHits = sgElytra.add(new IntSetting.Builder()
        .name("density-spam-hits")
        .description("Maximum attacks in DensitySpam mode.")
        .defaultValue(5)
        .min(1).max(20).sliderRange(1, 12)
        .visible(() -> elytraHitMode.get() == ElytraHitMode.DensitySpam)
        .build()
    );

    private final Setting<Integer> elytraSpamInterval = sgElytra.add(new IntSetting.Builder()
        .name("density-spam-interval")
        .description("Ticks between repeated DensitySpam attacks.")
        .defaultValue(1)
        .min(1).max(10).sliderRange(1, 5)
        .visible(() -> elytraHitMode.get() == ElytraHitMode.DensitySpam)
        .build()
    );

    private final Setting<Boolean> elytraRepeat = sgElytra.add(new BoolSetting.Builder()
        .name("repeat-elytra")
        .description("After a Wind Burst hit, re-equip the elytra and dive at the target again.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> elytraMaxRepeats = sgElytra.add(new IntSetting.Builder()
        .name("max-repeats")
        .description("0 means repeat forever.")
        .defaultValue(0)
        .min(0).max(50).sliderRange(0, 20)
        .visible(elytraRepeat::get)
        .build()
    );

    private final Setting<Integer> elytraRotationTicks = sgElytra.add(new IntSetting.Builder()
        .name("rotation-ticks")
        .description("Ticks used to turn toward the target while diving. Higher is smoother against strict rotation checks.")
        .defaultValue(3)
        .min(1).max(10).sliderRange(1, 8)
        .build()
    );

    private boolean wasOnGround = true;
    private float peakFall;
    private int landingGrace;
    private int prevSlot = -1;
    private int backTimer;
    private boolean awaitingBack;

    private enum MinRotationResetTiming { OnStart, OnSlowDown, Always }

    private enum DoublePopPhase { IDLE, WAITING_SPEAR, WAITING_STAB, BREACHED }
    private DoublePopPhase doublePopPhase = DoublePopPhase.IDLE;
    private Entity doublePopTarget;
    private float doublePopTargetHealth;
    private int doublePopTicks;
    private int doublePopCooldownTicks;
    private int doublePopSwapBack;
    private int doublePopOriginalSlot = -1;
    private int doublePopMaceSlot = -1;
    private int doublePopDensitySlot = -1;
    private boolean suppressSwap;

    private ElytraState elytraState = ElytraState.Idle;
    private Entity elytraTarget;
    private int elytraTicks;
    private int elytraCooldown;
    private boolean elytraAttackConfirmed;
    private int elytraSpamLeft;
    private int elytraSpamTimer;
    private boolean elytraDropped;
    private boolean elytraWeaponPrimed;
    private int savedChestSlot = -1;
    private int elytraRepeats;
    private ItemStack savedChest;
    private boolean chestEquipped;
    private boolean elytraRestorePending;
    private boolean rescueThrown;

    private boolean rotActive;
    private double rotCurrentYaw, rotCurrentPitch, rotTargetYaw, rotTargetPitch;
    private int rotTick;
    private double rotPrevYawDiff, rotPrevPitchDiff;
    private int rotStrikeToken;
    private boolean rotClientSide;
    private Runnable rotAttack;

    private float strafeYaw;
    private int strafeTicks;
    private int fallSpamRemaining;
    private int fallSpamTimer;
    private Entity fallSpamTarget;
    private boolean maceSpamActive;
    private Entity maceSpamTarget;
    private int maceSpamTimer;
    private int maceSpamOriginalSlot = -1;
    private int maceSpamSelectedSlot = -1;
    private Entity acquiredTarget;
    private Vec3d acquisitionLook;
    private final Map<String, Long> debugLastTick = new HashMap<>();
    private String lastStrikeBlockReason = "";
    private Entity generalAimTarget;
    private double generalOffsetX, generalOffsetY, generalOffsetZ;
    private int preFireTimer;
    private int autoBreachCooldown;
    private Entity autoBreachCommitTarget;
    private Entity pendingAutoBreachTarget;
    private long autoBreachCommitTick = -1;
    private boolean automatedAttackActive;
    private Entity slamTarget;
    private boolean slamStruck;
    private boolean postSlamBoost;
    private boolean observedUpward;
    private int boostTicks;
    private double lastFallDistance;

    public Mace() {
        super(AsdUnionsAssist.CATEGORY, "mace",
            "Attribute-swaps to your best mace on attack and auto-targets missed clicks with a perfect rotation.");
    }

    public boolean isAutoPearlTpEnabled() {
        return autoPearlTp.get();
    }

    @Override
    public void onDeactivate() {
        stopMaceSpam();
        restoreOwnSlot();
        resetFallTracking();
        if (!restoreAndVerifyElytra()) elytraRestorePending = true;
        resetElytra();
        strafeTicks = 0;
        fallSpamRemaining = 0;
        fallSpamTarget = null;
        autoBreachCooldown = 0;
        autoBreachCommitTarget = null;
        pendingAutoBreachTarget = null;
        automatedAttackActive = false;
        autoBreachCommitTick = -1;
        acquiredTarget = null;
        acquisitionLook = null;
        postSlamBoost = false;
        observedUpward = false;
        boostTicks = 0;
        debugLastTick.clear();
        rotActive = false;
        rotAttack = null;
        rotStrikeToken++;
        resetDoublePop();
    }

    @Override
    public void onActivate() {
    }

    private void armStrafe(float yaw) {
        if (!strafe.get() || rotationMode.get() != RotationMode.Silent) return;
        strafeYaw = yaw;
        strafeTicks = Math.max(strafeTicks, Math.max(1, keepRotation.get() ? resetTicks.get() : 1));
    }

    /**
     * Every left click. If the crosshair is already on a valid entity we let the
     * normal attack path run (AttackEntityEvent handles the swap). Otherwise we
     * find a target and queue the attack after the rotation packet has been sent.
     */
    @EventHandler(priority = EventPriority.HIGH)
    private void onDoAttack(DoAttackEvent event) {
        if (doublePopPhase != DoublePopPhase.IDLE) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        if (mc.crosshairTarget instanceof EntityHitResult hit && respectWebs.get()
            && !webHittable(hit.getEntity())) {
            event.cancel();
            return;
        }

        boolean falling = !mc.player.isOnGround()
            && (mc.player.getVelocity().y < 0 || mc.player.fallDistance > slamThreshold.get());
        if (!autoTarget.get() && !(alwaysHit.get() && falling)) return;
        if (!holdingRequiredItem()) return;

        if (slamOnHeight.get()) return;
        if (mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())) return;

        Entity target = findTarget();
        if (target == null || !FriendManager.shouldAttack(target)) return;

        event.cancel();

        Vec3d webPoint = maceAimPoint(target);
        double yaw = MathHelper.wrapDegrees(webPoint != null ? Rotations.getYaw(webPoint) : Rotations.getYaw(target));
        double pitch = webPoint != null ? Rotations.getPitch(webPoint) : Rotations.getPitch(target, Target.Body);
        armStrafe((float) yaw);

        Runnable attack = () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (!strikeCommitValid(target, 0.0, true)) return;

            performSwap(target);
            if (!holdingMace()) return;
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
            queueFallSpam(target);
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

    private boolean handleAimAssist(DoAttackEvent event) {
        boolean slam = canSmash();
        boolean enabled = slam ? densityAimAssist.get() : breachAimAssist.get();
        if (!enabled) return false;

        RotationMode mode = slam ? densityRotation.get() : breachRotation.get();
        double reach = slam ? densityReach.get() : breachReach.get();

        Entity target = mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())
            ? hit.getEntity()
            : findTarget();
        if (target == null || !isValidTarget(target)) return false;

        double distance = target.distanceTo(mc.player);
        if (distance > reach) return false;

        // If the crosshair ray already lands on this entity, the vanilla swing
        // hits it - we only need the mace swap (handled by AttackEntityEvent).
        if (mc.crosshairTarget instanceof EntityHitResult hit && hit.getEntity() == target) return false;

        event.cancel();
        strikeWithMode(target, mode, slam);
        return true;
    }

    /** Direct crosshair hits: swap only, the vanilla attack already lands. */
    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (suppressSwap || !holdingRequiredItem()) return;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;
        Entity target = event.entity;
        if (automatedAttackActive) return;
        if (target == autoBreachCommitTarget && mc.world.getTime() == autoBreachCommitTick) {
            event.cancel();
            return;
        }
        if (respectWebs.get() && !webHittable(target)) {
            event.cancel();
            return;
        }
        if (!isValidTarget(target)) return;
        if (elytraState == ElytraState.WaitingOutcome && target == elytraTarget) {
            elytraAttackConfirmed = true;
        }
        performSwap(target);
    }

    /** Gate the whole module on the item in your main hand (sword by default). */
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

    /** Automatic Breach swaps: independent from slam, works at ordinary melee reach. */
    private void updateAutoBreach() {
        if (!autoBreach.get() || !isActive() || mc.player == null || mc.world == null) return;
        if (autoBreachCooldown > 0) { autoBreachCooldown--; return; }
        if (doublePopPhase != DoublePopPhase.IDLE || maceSpamActive || rotAttack != null) return;
        if (elytraMacing.get() && elytraState != ElytraState.Idle) return;
        if (autoSlam.get() && readyToSlam()) return; // Slam owns the strike while a real smash is ready.
        if (mc.player.getAttackCooldownProgress(0.5f) < 0.95f) return;

        Entity target = findTargetAcquisition();
        if (target == null || !target.isAlive() || !isValidTarget(target)
            || !FriendManager.shouldAttack(target) || !webHittable(target)) return;
        double distance = target.distanceTo(mc.player);
        if (distance > breachReach.get()) return;

        pendingAutoBreachTarget = target;
        strikeWithMode(target, breachRotation.get(), false);
        debugHit("auto-breach-" + target.getId(), "auto Breach hit distance=" + round1(distance));
    }

    /** Lock the current look target and slam it as soon as fall height is reached. */
    private void updateAutoSlam() {
        double fall = mc.player.fallDistance;
        double fallDrop = lastFallDistance - fall;
        lastFallDistance = fall;
        // Explicit post-slam cycle tracking. A landed mace resets fall distance
        // and any boost (wind charge/elytra) launches the player upward. Only
        // after that upward phase ends do we arm the next slam.
        if (mc.player.isOnGround()) {
            slamStruck = false;
            postSlamBoost = false;
            observedUpward = false;
            boostTicks = 0;
        }
        if (slamStruck && (fallDrop > 1.0f || mc.player.getVelocity().y > 0.5)) {
            postSlamBoost = true;
            boostTicks = 0;
        }
        if (postSlamBoost) {
            if (mc.player.getVelocity().y > 0.05) {
                observedUpward = true;
                boostTicks = 0;
            } else if (observedUpward && ++boostTicks >= 2) {
                postSlamBoost = false;
                observedUpward = false;
                boostTicks = 0;
                slamStruck = false;
                cancelRotationStrike();
            }
        }

        if ((!slamOnHeight.get() && !autoSlam.get()) || !isActive()) {
            debugHit("gate-disabled", "disabled: autoSlam=" + autoSlam.get() + " slamOnHeight=" + slamOnHeight.get());
            return;
        }
        if (doublePopPhase != DoublePopPhase.IDLE) {
            debugHit("gate-doublepop", "doublePopPhase=" + doublePopPhase);
            return;
        }
        if (mc.player.isOnGround()) slamStruck = false;
        if (slamStruck || mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) {
            debugHit("gate-air", "slamStruck=" + slamStruck + " gliding=" + mc.player.isGliding()
                + " slowfall=" + mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING));
            return;
        }
        if (elytraMacing.get() && elytraState != ElytraState.Idle) {
            debugHit("gate-elytra", "elytraState=" + elytraState);
            return;
        }

        Entity target;
        if (autoSlam.get()) {
            target = findTargetAcquisition();
            acquiredTarget = target;
            slamTarget = target;
            if (target == null || !target.isAlive()) {
                debugHit("acquire", "no live target (acquisition range " + targeterRange.get() + ")");
                cancelRotationStrike();
                return;
            }
            if (!webHittableForSlam(target)) {
                debugHit("web", "target " + target.getId() + " blocked by web check");
                cancelRotationStrike();
                slamTarget = null;
                return;
            }
            // Acquire far away, but do not rotate or attack until the target is
            // in legit range or closing into it.
            double distance = target.distanceTo(mc.player);
            if (distance > targeterActivationRange.get()) {
                debugHit("activation", "target " + target.getId() + " distance=" + round1(distance)
                    + " > activation=" + targeterActivationRange.get());
                cancelRotationStrike();
                return;
            }
        } else {
            target = findTarget();
            if (target == null || !target.isAlive()) {
                cancelRotationStrike();
                return;
            }
            if (!webHittableForSlam(target)) {
                cancelRotationStrike();
                slamTarget = null;
                return;
            }
            slamTarget = target;
        }

        if (mc.player.isOnGround()) return;

        if (maceSpamFallback.get() && mc.player.fallDistance >= maceSpamHeight.get()
            && startMaceSpam(target)) {
            debugHit("spam-fallback-" + target.getId(), "mace spam fallback engaged");
            return;
        }

        if (!canSmash()) {
            // FDP-style preparation: start the legitimate turn as soon as the
            // fall is deep enough to reach slam height, but do not strike yet.
            double distance = target.distanceTo(mc.player);
            boolean inAttackRange = distance <= targetRange.get();
            double dx = mc.player.getX() - target.getX();
            double dy = mc.player.getY() - target.getY();
            double dz = mc.player.getZ() - target.getZ();
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double closing = len > 1.0E-6
                ? ((target.getVelocity().x - mc.player.getVelocity().x) * dx
                    + (target.getVelocity().y - mc.player.getVelocity().y) * dy
                    + (target.getVelocity().z - mc.player.getVelocity().z) * dz) / len
                : 0.0;
            boolean aboutToEnter = closing > 0.0
                && (distance - targetRange.get()) / closing <= 5.0;
            boolean descending = mc.player.getVelocity().y < 0 || mc.player.fallDistance > 0.0;
            boolean startRotation = autoSlam.get()
                ? (inAttackRange || (descending && aboutToEnter))
                : mc.player.fallDistance >= slamThreshold.get() * 0.5;
            if (startRotation) {
                debugHit("pre-rotate-" + target.getId(), "preparing rotation for " + target.getId()
                    + " fall=" + round1(fall) + " distance=" + round1(distance)
                    + " closing=" + round1(closing) + " velocityY=" + round1(mc.player.getVelocity().y));
                Vec3d point = maceAimPoint(target);
                double yaw = MathHelper.wrapDegrees(point != null ? Rotations.getYaw(point) : Rotations.getYaw(target));
                double pitch = point != null ? Rotations.getPitch(point) : Rotations.getPitch(target, Target.Body);
                armStrafe((float) yaw);
                requestRotation(yaw, pitch, rotationMode.get(), null);
            } else {
                debugHit("no-rotation-" + target.getId(), "waiting: fall=" + round1(fall)
                    + " distance=" + round1(distance) + " closing=" + round1(closing)
                    + " velocityY=" + round1(mc.player.getVelocity().y));
            }
            updatePreFire(target);
            return;
        }

        debugHit("strike-start", "target " + target.getId() + " fall=" + round1(mc.player.fallDistance)
            + " distance=" + round1(target.distanceTo(mc.player)) + " velocityY=" + round1(mc.player.getVelocity().y));
        slamStruck = true;
        strikeTarget(target);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!isActive() || !highlightSlamTarget.get()) return;
        if (slamTarget == null || !slamTarget.isAlive() || mc.world == null) return;
        if (!FriendManager.shouldAttack(slamTarget)) return;

        Box box = slamTarget.getBoundingBox();
        Color side = new Color(255, 0, 0, 30);
        Color line = new Color(255, 0, 0, 255);
        event.renderer.box(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
            side, line, ShapeMode.Both, 0);
    }

    /**
     * Port of FDPClient's Rotation.applyStrafeToPlayer (bestnub), driven by
     * RotationUtils.onStrafe with Polar's KillAura Strafe true / Strict false.
     */
    @EventHandler(priority = EventPriority.HIGH)
    private void onPlayerMove(PlayerMoveEvent event) {
        if (!strafe.get() || rotationMode.get() != RotationMode.Client
            || strafeTicks <= 0 || mc.player == null || event.movement == null) return;

        float diff = (float) Math.toRadians(MathHelper.wrapDegrees(mc.player.getYaw() - strafeYaw));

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


    /** Hold a mace and click repeatedly once the fall is deep enough. */
    private boolean startMaceSpam(Entity target) {
        if (!maceSpamFallback.get() || target == null || mc.player == null) return false;
        if (maceSpamActive && maceSpamTarget == target) return true;
        if (maceSpamActive) stopMaceSpam();

        if (awaitingBack) restoreOwnSlot();
        int slot = findMaceSlot(true);
        if (slot == -1) slot = findAnyMaceSlot();
        if (slot == -1) return false;

        maceSpamSelectedSlot = slot;
        int current = mc.player.getInventory().getSelectedSlot();
        if (current != slot) {
            maceSpamOriginalSlot = current;
            if (!InvUtils.swap(slot, false)) {
                maceSpamOriginalSlot = -1;
                return false;
            }
        }

        maceSpamActive = true;
        maceSpamTarget = target;
        maceSpamTimer = 0;
        slamStruck = true;
        cancelRotationStrike();
        fallSpamRemaining = 0;
        fallSpamTarget = null;
        return true;
    }

    private void updateMaceSpam() {
        if (!maceSpamActive) return;
        if (!isActive() || mc.player == null || mc.interactionManager == null) {
            stopMaceSpam();
            return;
        }
        if (mc.player.isOnGround() || mc.player.isGliding()
            || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)
            || mc.player.getVelocity().y >= 0) {
            stopMaceSpam();
            return;
        }

        Entity target = maceSpamTarget;
        if (target == null || !target.isAlive() || !webHittableForSlam(target)
            || !FriendManager.shouldAttack(target)) {
            stopMaceSpam();
            return;
        }
        if (!holdingMace()) {
            stopMaceSpam();
            return;
        }
        if (doublePopPhase != DoublePopPhase.IDLE || (elytraMacing.get() && elytraState != ElytraState.Idle)) {
            stopMaceSpam();
            return;
        }
        if (maceSpamTimer-- > 0) return;

        Vec3d aim = maceAimPoint(target);
        float yaw = (float) (aim != null ? Rotations.getYaw(aim) : Rotations.getYaw(target));
        float pitch = (float) (aim != null ? Rotations.getPitch(aim) : Rotations.getPitch(target, Target.Body));
        requestRotation(yaw, pitch, RotationMode.Client, () -> {
            if (!maceSpamActive || !holdingMace()) return;
            if (!strikeCommitValid(target, 0.5, false)) return;
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
        });
        maceSpamTimer = Math.max(0, maceSpamDelay.get());
    }

    private void stopMaceSpam() {
        cancelRotationStrike();
        maceSpamActive = false;
        maceSpamTarget = null;
        maceSpamTimer = 0;
        if (maceSpamOriginalSlot != -1 && mc.player != null
            && mc.player.getInventory().getSelectedSlot() == maceSpamSelectedSlot) {
            InvUtils.swap(maceSpamOriginalSlot, false);
        }
        maceSpamOriginalSlot = -1;
        maceSpamSelectedSlot = -1;
    }

    private void queueFallSpam(Entity target) {
        if (maceSpamActive) return;
        if (!fallSpam.get() || target == null) return;
        if (-mc.player.getVelocity().y * 20 < fallSpamSpeed.get()) return;
        fallSpamRemaining = fallSpamClicks.get();
        fallSpamTarget = target;
        fallSpamTimer = Math.max(0, fallSpamDelay.get());
    }

    private void updateFallSpam() {
        if (fallSpamRemaining <= 0 || fallSpamTarget == null || mc.player == null) return;
        if (doublePopPhase != DoublePopPhase.IDLE) return;
        if (mc.currentScreen != null) return;
        if (fallSpamTimer-- > 0) return;
        if (!fallSpamTarget.isAlive() || !webHittableForSlam(fallSpamTarget)) {
            fallSpamRemaining = 0;
            fallSpamTarget = null;
            return;
        }

        Vec3d aim = maceAimPoint(fallSpamTarget);
        float yaw = (float) (aim != null ? Rotations.getYaw(aim) : Rotations.getYaw(fallSpamTarget));
        float pitch = (float) (aim != null ? Rotations.getPitch(aim) : Rotations.getPitch(fallSpamTarget, Target.Body));
        Entity spamTarget = fallSpamTarget;
        if (!FriendManager.shouldAttack(spamTarget)) return;
        requestRotation(yaw, pitch, RotationMode.Client, () -> {
            if (fallSpamTarget != spamTarget || !strikeCommitValid(spamTarget, 0.5, false)) return;
            performSwap(spamTarget);
            if (!holdingMace()) return;
            mc.interactionManager.attackEntity(mc.player, spamTarget);
            mc.player.swingHand(Hand.MAIN_HAND);
        });

        fallSpamRemaining--;
        fallSpamTimer = Math.max(0, fallSpamDelay.get());
    }

    private boolean isValidTarget(Entity entity) {
        return entity != null && entity != mc.player && entity != mc.getCameraEntity()
            && entity.isAlive() && !entity.isSpectator()
            && entities.get().contains(entity.getType())
            && FriendManager.shouldAttack(entity)
            && webHittable(entity);
    }

    /** Cobweb gate shared by every Mace selection and strike path. */
    private boolean webHittable(Entity entity) {
        if (!respectWebs.get() || entity == null || mc.world == null || mc.player == null) return true;
        if (!WebHitbox.isWebbed(mc.world, entity)) return true;
        float exposure = WebHitbox.exposurePercent(mc.world, entity);
        if (exposure <= webExposureMin.get().floatValue()) {
            logWebSkip(entity, String.format("only %.1f%% of hitbox exposed (need > %.1f%%)",
                exposure, webExposureMin.get()));
            return false;
        }
        if (WebHitbox.exposedAimPoint(mc.world, entity, mc.player.getEyePos()) == null) {
            logWebSkip(entity, "exposed part blocked by cobweb");
            return false;
        }
        return true;
    }

    /** Slam-specific gate: a partial-web slam still needs real fall distance. */
    private boolean webHittableForSlam(Entity entity) {
        if (!webHittable(entity)) return false;
        if (requireFallForWebHit.get() && mc.world != null
            && WebHitbox.isWebbed(mc.world, entity) && !canSmash()) {
            logWebSkip(entity, "not fallen far enough to reach exposed hitbox");
            return false;
        }
        return true;
    }

    /** Stable general-direction aim point for one target; avoids perfect center every time. */
    private Vec3d maceAimPoint(Entity entity) {
        if (entity == null) return null;
        if (aimMode.get() == AimMode.Exposed) return webAimPoint(entity);
        if (aimMode.get() == AimMode.Center) return null;
        if (generalAimTarget != entity) {
            generalAimTarget = entity;
            double jitter = ThreadLocalRandom.current().nextDouble(-1.0, 1.0) * aimRandomness.get();
            generalOffsetX = 0.5 + jitter * 0.25;
            generalOffsetY = 0.55 + Math.abs(jitter) * 0.2;
            generalOffsetZ = 0.5 - jitter * 0.25;
        }
        Box box = entity.getBoundingBox();
        Vec3d velocity = entity.getVelocity();
        double distance = mc.player != null ? entity.distanceTo(mc.player) : 0.0;
        int leadTicks = Math.min(20, (int) Math.max(0.0, distance / 1.2));
        return new Vec3d(
            box.minX + (box.maxX - box.minX) * generalOffsetX + velocity.x * leadTicks,
            box.minY + (box.maxY - box.minY) * generalOffsetY + velocity.y * leadTicks,
            box.minZ + (box.maxZ - box.minZ) * generalOffsetZ + velocity.z * leadTicks
        );
    }

    private void updatePreFire(Entity target) {
        if (!preFire.get() || target == null || mc.player == null || mc.interactionManager == null) return;
        if (preFireTimer-- > 0) return;
        if (maceSpamActive || doublePopPhase != DoublePopPhase.IDLE || rotAttack != null) return;
        if (!strikeCommitValid(target, Math.min(1.0, 0.25 * preFireTicks.get()), false)) return;

        Vec3d point = maceAimPoint(target);
        double yaw = point != null ? Rotations.getYaw(point) : Rotations.getYaw(target);
        double pitch = point != null ? Rotations.getPitch(point) : Rotations.getPitch(target, Target.Body);
        double currentYaw = applyServerSide.get() ? Rotations.serverYaw : mc.player.getYaw();
        double currentPitch = applyServerSide.get() ? Rotations.serverPitch : mc.player.getPitch();
        if (Math.abs(MathHelper.wrapDegrees(currentYaw - yaw)) > 15.0
            || Math.abs(currentPitch - pitch) > 15.0) return;

        performSwap(target);
        if (!holdingMace()) return;
        mc.interactionManager.attackEntity(mc.player, target);
        mc.player.swingHand(Hand.MAIN_HAND);
        preFireTimer = Math.max(1, preFireTicks.get());
    }

    private Vec3d webAimPoint(Entity entity) {
        if (!respectWebs.get() || entity == null || mc.world == null || mc.player == null) return null;
        return WebHitbox.exposedAimPoint(mc.world, entity, mc.player.getEyePos());
    }

    private long lastWebLogTick;
    private void logWebSkip(Entity entity, String reason) {
        if (mc.world == null || mc.world.getTime() - lastWebLogTick < 20) return;
        lastWebLogTick = mc.world.getTime();
        System.out.println("[Mace-Web] skipped " + entity.getName().getString() + ": " + reason);
    }

    /**
     * Port of the 1.8.9 client's KillAuraTargeter: cast a ray along the current
     * look direction, test it against expanded entity hitboxes, gate by angle /
     * range / visibility, then rank the survivors.
     */
    /** KillAura-style persistent target: closest to the user's look and closest in distance. */
    private Entity findTargetAcquisition() {
        if (mc.player == null || mc.world == null) return null;
        double range = targeterRange.get();
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        if (!rotActive && rotAttack == null || acquisitionLook == null) {
            acquisitionLook = mc.player.getRotationVec(1.0f);
        }
        Vec3d look = acquisitionLook;
        Box searchBox = mc.player.getBoundingBox().expand(range);

        Entity best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (Entity entity : mc.world.getOtherEntities(mc.player, searchBox,
            e -> !e.isSpectator() && e.canHit() && entities.get().contains(e.getType())
                && FriendManager.shouldAttack(e))) {
            if (!(entity instanceof LivingEntity living) || living.isDead()) continue;
            if (!webHittable(entity)) continue;
            if (!throughWalls.get() && !PlayerUtils.canSeeEntity(entity)) continue;

            Vec3d to = entity.getBoundingBox().getCenter().subtract(start);
            double dist = to.length();
            if (dist > range || dist < 1.0E-6) continue;

            double cos = look.dotProduct(to.multiply(1.0 / dist));
            double score = (1.0 - cos) * range + dist;
            if (score < bestScore) {
                bestScore = score;
                best = entity;
            }
        }
        return best;
    }

    private Entity findTarget() {
        return findTarget(targetRange.get(), targetAngle.get(), false);
    }

    private Entity findTarget(double range, double angleDegrees, boolean preferPlayers) {
        Vec3d start = mc.player.getCameraPosVec(1.0f);
        Vec3d look = mc.player.getRotationVec(1.0f);
        Vec3d end = start.add(look.multiply(range));

        boolean omnidirectional = angleDegrees >= 180.0;
        Box searchBox = omnidirectional
            ? mc.player.getBoundingBox().expand(range)
            : mc.player.getBoundingBox().stretch(look.multiply(range)).expand(hitboxPadding.get() + 1.0);

        double cosLimit = Math.cos(Math.toRadians(angleDegrees));
        Entity best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (Entity entity : mc.world.getOtherEntities(mc.player, searchBox,
            e -> !e.isSpectator() && e.canHit() && entities.get().contains(e.getType())
                && FriendManager.shouldAttack(e))) {
            if (!(entity instanceof LivingEntity living) || living.isDead()) continue;
            if (!webHittable(entity)) continue;
            if (!throughWalls.get() && !PlayerUtils.canSeeEntity(entity)) continue;

            Vec3d to = entity.getBoundingBox().getCenter().subtract(start);
            double dist = to.length();
            if (dist > range || dist < 1.0E-6) continue;

            double cos = look.dotProduct(to.multiply(1.0 / dist));
            if (cos < cosLimit) continue;

            boolean rayHit = !omnidirectional
                && entity.getBoundingBox().expand(hitboxPadding.get()).raycast(start, end).isPresent();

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

    /** Arm only while the player is already holding a spear in attack mode. */
    private void startTriplePop() {
        if (doublePopPhase != DoublePopPhase.IDLE || doublePopCooldownTicks > 0) return;
        Entity target = mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())
            ? hit.getEntity()
            : findTarget(doublePopRange.get(), 90.0, false);
        tryArm(target);
    }

    private boolean tryArm(Entity target) {
        if (doublePopPhase != DoublePopPhase.IDLE || doublePopCooldownTicks > 0) return false;
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return false;
        if (!doublePopEnabled.get()) return false;
        if (mc.player.isOnGround() || mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        if (!canSmash() || mc.player.fallDistance <= slamThreshold.get().floatValue()) return false;

        Spear spearModule = Modules.get().get(Spear.class);
        if (spearModule == null || !spearModule.isActive()) return false;
        if (!mc.player.getMainHandStack().isIn(ItemTags.SPEARS)
            && !mc.player.getOffHandStack().isIn(ItemTags.SPEARS)) return false;
        if (!(target instanceof LivingEntity living) || !isValidTarget(target) || !webHittable(target)) return false;
        double distance = target.distanceTo(mc.player);
        if (distance < 2.0 || distance > doublePopRange.get()) return false;

        int breach = findMaceSlot(false);
        int density = findMaceSlot(true);
        if (breach == -1 || density == -1) return false;
        if (density == breach) {
            int other = findOtherMaceSlot(breach);
            if (other != -1) density = other;
        }

        doublePopOriginalSlot = mc.player.getInventory().getSelectedSlot();
        doublePopMaceSlot = breach;
        doublePopDensitySlot = density;
        doublePopTarget = target;
        doublePopTargetHealth = living.getHealth();
        doublePopTicks = 0;
        doublePopPhase = DoublePopPhase.WAITING_SPEAR;
        info("Triple pop armed: waiting for the spear hit on " + target.getName().getString());
        return true;
    }

    public static boolean isTriplePopWaiting() {
        Mace mace = Modules.get().get(Mace.class);
        return mace != null && mace.doublePopPhase == DoublePopPhase.WAITING_SPEAR;
    }

    /** Prevent Mace's generic attack handler from swapping on an external spear stab. */
    public static void suppressAttackSwap(boolean suppress) {
        Mace mace = Modules.get().get(Mace.class);
        if (mace != null) mace.suppressSwap = suppress;
    }

    /** Called by the Spear module the moment a Lunge/piercing stab is sent. */
    public static void onSpearStab(Entity target) {
        Mace mace = Modules.get().get(Mace.class);
        if (mace != null) mace.armStabDoublePop(target);
    }

    private void armStabDoublePop(Entity target) {
        if (!isActive()) return;
        if (doublePopPhase != DoublePopPhase.IDLE || !doublePopEnabled.get()) return;
        if (mc.player == null || mc.interactionManager == null || mc.world == null) return;
        if (target == null || !target.isAlive() || !FriendManager.shouldAttack(target)) return;
        if (!(target instanceof LivingEntity living) || !isValidTarget(target)) return;
        if (!webHittable(target)) return;
        double distance = target.distanceTo(mc.player);
        if (distance < 1.0 || distance > doublePopRange.get()) return;

        int breach = findMaceSlot(false);
        if (breach == -1) return;

        Spear spearModule = Modules.get().get(Spear.class);
        if (spearModule != null) spearModule.cancelPendingSwapBack();

        doublePopOriginalSlot = mc.player.getInventory().getSelectedSlot();
        doublePopMaceSlot = breach;
        doublePopDensitySlot = -1;
        doublePopTarget = target;
        doublePopTargetHealth = living.getHealth();
        doublePopTicks = 0;
        doublePopPhase = DoublePopPhase.WAITING_STAB;
        info("Stab double pop armed: waiting for the spear hit on " + target.getName().getString());
    }

    private void handleStabHit() {
        if (doublePopPhase != DoublePopPhase.WAITING_STAB) return;
        if (doublePopTarget == null || !doublePopTarget.isAlive()) {
            abortDoublePop();
            return;
        }
        if (!FriendManager.shouldAttack(doublePopTarget) || !webHittable(doublePopTarget)) {
            abortDoublePop();
            return;
        }
        performMaceStrike(doublePopMaceSlot, "Stab swap");
        doublePopSwapBack = 2;
        doublePopCooldownTicks = doublePopCooldown.get();
        doublePopPhase = DoublePopPhase.IDLE;
        doublePopTarget = null;
        info("Stab double pop complete");
    }

    private void handleSpearAttack(Entity target) {
        if (!FriendManager.shouldAttack(target)) return;
        if (!(target instanceof LivingEntity living)) return;
        if (doublePopPhase == DoublePopPhase.IDLE) {
            // The spear can attack a different entity than the one Mace picked.
            // Arm from the actual spear target instead of losing the hit.
            if (!tryArm(target)) return;
        }
        if (doublePopPhase != DoublePopPhase.WAITING_SPEAR) return;

        doublePopTarget = target;
        doublePopTargetHealth = living.getHealth();
        if (mc.player == null || mc.player.isOnGround() || !canSmash()
            || !webHittable(target)) {
            abortDoublePop();
            return;
        }
        // Same tick as the spear attack: swap to Breach so the server still
        // uses the spear's cached attack attributes while Breach strips armour.
        performMaceStrike(doublePopMaceSlot, "Breach");
        if (doublePopPhase == DoublePopPhase.WAITING_SPEAR) return;
        doublePopPhase = DoublePopPhase.BREACHED;
    }

    private int findOtherMaceSlot(int avoid) {
        for (int i = 0; i < 9; i++) {
            if (i == avoid) continue;
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof MaceItem) return i;
        }
        return -1;
    }

    private void updateTriplePop() {
        if (mc.player == null || mc.interactionManager == null) {
            resetDoublePop();
            return;
        }

        if (doublePopCooldownTicks > 0) doublePopCooldownTicks--;

        if (doublePopPhase == DoublePopPhase.IDLE) {
            startTriplePop();
            if (doublePopPhase != DoublePopPhase.IDLE) return;
            if (doublePopSwapBack > 0 && --doublePopSwapBack == 0) {
                if (doublePopOriginalSlot != -1) InvUtils.swap(doublePopOriginalSlot, false);
                doublePopOriginalSlot = -1;
                doublePopMaceSlot = -1;
                doublePopDensitySlot = -1;
            }
            return;
        }

        doublePopTicks++;
        boolean targetGone = doublePopTarget == null || !doublePopTarget.isAlive()
            || doublePopTarget.distanceTo(mc.player) > doublePopRange.get() + 2.0;
        if (doublePopTicks > doublePopTimeout.get() || targetGone
            || !doublePopEnabled.get()) {
            abortDoublePop();
            return;
        }

        float health = doublePopTarget instanceof LivingEntity currentTarget ? currentTarget.getHealth() : 0;
        if (doublePopPhase == DoublePopPhase.WAITING_STAB) {
            if (health < doublePopTargetHealth - 0.01f) handleStabHit();
            return;
        }
        if (doublePopPhase == DoublePopPhase.WAITING_SPEAR) {
            // Normal left-click spear attacks do not always go through the
            // Spear helper callback. A health drop is the fallback trigger.
            if (health < doublePopTargetHealth - 0.01f) handleSpearAttack(doublePopTarget);
            return;
        }

        performMaceStrike(doublePopDensitySlot, "Density");
        slamStruck = true;
        doublePopSwapBack = 2;
        doublePopCooldownTicks = doublePopCooldown.get();
        doublePopPhase = DoublePopPhase.IDLE;
        doublePopTarget = null;
        info("Triple pop complete");
    }

    private void performMaceStrike(int slot, String label) {
        if (mc.player == null || mc.interactionManager == null || doublePopTarget == null) return;
        if (slot != mc.player.getInventory().getSelectedSlot()) {
            suppressSwap = true;
            InvUtils.swap(slot, false);
            suppressSwap = false;
        }
        if (mc.player.getInventory().getSelectedSlot() != slot) {
            abortDoublePop();
            return;
        }
        ItemStack held = mc.player.getInventory().getStack(slot);
        if (held.isEmpty() || !(held.getItem() instanceof MaceItem)) {
            abortDoublePop();
            return;
        }

        Vec3d webPoint = maceAimPoint(doublePopTarget);
        float yaw = (float) (webPoint != null ? Rotations.getYaw(webPoint) : Rotations.getYaw(doublePopTarget));
        float pitch = (float) (webPoint != null ? Rotations.getPitch(webPoint) : Rotations.getPitch(doublePopTarget, Target.Body));
        Entity strikeTarget = doublePopTarget;
        if (!FriendManager.shouldAttack(strikeTarget)) return;
        if (strikeTarget.distanceTo(mc.player) > targetRange.get() + 1.0) return;
        requestRotation(yaw, pitch, RotationMode.Client, () -> {
            if (doublePopPhase == DoublePopPhase.IDLE || doublePopTarget != strikeTarget
                || !strikeCommitValid(strikeTarget, 0.0, false)) return;
            mc.interactionManager.attackEntity(mc.player, strikeTarget);
            mc.player.swingHand(Hand.MAIN_HAND);
            info("Triple pop: " + label + " mace hit");
        });
    }

    private void abortDoublePop() {
        if (mc.player != null && doublePopOriginalSlot != -1) InvUtils.swap(doublePopOriginalSlot, false);
        doublePopCooldownTicks = doublePopCooldown.get();
        resetDoublePop();
    }

    private void resetDoublePop() {
        cancelRotationStrike();
        doublePopPhase = DoublePopPhase.IDLE;
        doublePopTarget = null;
        doublePopTicks = 0;
        doublePopSwapBack = 0;
        doublePopOriginalSlot = -1;
        doublePopMaceSlot = -1;
        doublePopDensitySlot = -1;
    }

    private int findSpearSlot() {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.isIn(ItemTags.SPEARS)) return i;
        }
        return -1;
    }

    private int findAnyMaceSlot() {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.getItem() instanceof MaceItem) return i;
        }
        return -1;
    }

    // ── Swap lifecycle ────────────────────────────────────────────────────────

    private void performSwap(Entity target) {
        performSwap(target, canSmash());
    }

    private void performSwap(Entity target, boolean slam) {
        if (mc.player == null) return;
        // A pending swap-back must never swallow the next hit's breach swap.
        if (awaitingBack) restoreOwnSlot();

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
        updateMaceSpam();
        if (maceSpamActive) return;
        updateFallSpam();

        updateTriplePop();
        updateElytraMacing();
        updateAutoSlam();
        updateAutoBreach();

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

        if (elytraRestorePending && !restoreAndVerifyElytra()) return;

        if (!elytraMacing.get() || mc.world == null || mc.player == null) {
            if (chestEquipped && !restoreAndVerifyElytra()) elytraRestorePending = true;
            resetElytra();
            return;
        }

        switch (elytraState) {
            case Idle -> {
                if (!mc.player.isGliding() || elytraCooldown > 0) return;
                Entity target = elytraTargetFromLook();
                if (target == null) return;
                elytraTarget = target;
                elytraState = ElytraState.Dropping;
                elytraTicks = 0;
                rescueThrown = false;
            }
            case Dropping -> {
                elytraTicks++;
                if (elytraTarget == null || !elytraTarget.isAlive()) {
                    restoreElytra();
                    resetElytra();
                    return;
                }
                if (elytraRockets.get() && elytraTicks % Math.max(1, rocketDelay.get()) == 0
                    && !fireElytraRocket()) {
                    finishElytra();
                    return;
                }
                if (elytraTicks > 200) {
                    finishElytra();
                    return;
                }
                // Stop gliding while there is still enough height to build a
                // real smash. The strike itself happens later, in Diving.
                double dx = elytraTarget.getX() - mc.player.getX();
                double dz = elytraTarget.getZ() - mc.player.getZ();
                double horizontal = Math.hypot(dx, dz);
                double projectedHeight = (mc.player.getY() - elytraTarget.getY())
                    + mc.player.getVelocity().y * 2.0;
                boolean descending = mc.player.getVelocity().y < 0;
                boolean releaseWindow = descending && projectedHeight <= 3.0 && horizontal <= 3.0;
                boolean closeEnough = elytraTarget.distanceTo(mc.player) <= doublePopRange.get() + 6.0;
                boolean height = mc.player.getY() - elytraTarget.getY() >= diveSpeed.get();
                if (releaseWindow || (elytraTicks >= 180 && descending && closeEnough && height)) {
                    if (!dropElytraNow()) {
                        // Without a chestplate swap we cannot end server-side glide.
                        finishElytra();
                        return;
                    }
                    elytraDropped = true;
                    elytraAttackConfirmed = false;
                    elytraTicks = 0;
                    elytraState = ElytraState.Diving;
                }
            }
            case Diving -> {
                elytraTicks++;
                if (elytraTarget == null || !elytraTarget.isAlive()) {
                    finishElytra();
                    return;
                }
                if (!elytraWeaponPrimed) {
                    if (elytraHitMode.get() == ElytraHitMode.DensitySpam) {
                        int density = findMaceSlot(true);
                        if (density == -1) density = findAnyMaceSlot();
                        if (density == -1) {
                            finishElytra();
                            return;
                        }
                        awaitingBack = false;
                        prevSlot = -1;
                        backTimer = 0;
                        suppressSwap = true;
                        InvUtils.swap(density, false);
                        suppressSwap = false;
                    }
                    elytraWeaponPrimed = true;
                    elytraTicks = 0;
                    return;
                }
                elytraAimSmooth(elytraTarget);
                boolean inReach = elytraTarget.distanceTo(mc.player) <= doublePopRange.get();
                boolean falling = !mc.player.isOnGround() && !mc.player.isGliding()
                    && mc.player.fallDistance > slamThreshold.get();
                if (inReach && falling) {
                    elytraAttackConfirmed = false;
                    elytraTicks = 0;
                    elytraState = ElytraState.WaitingOutcome;
                    elytraStrike(elytraTarget);
                } else if (mc.player.isOnGround() || elytraTicks > 120) {
                    finishElytra();
                }
            }
            case WaitingOutcome -> {
                elytraTicks++;
                if (elytraAttackConfirmed) {
                    elytraRepeats++;
                    boolean limitReached = elytraMaxRepeats.get() > 0
                        && elytraRepeats >= elytraMaxRepeats.get();
                    if (!elytraRepeat.get() || limitReached) {
                        finishElytra();
                    } else {
                        elytraTicks = 0;
                        elytraState = ElytraState.Relaunching;
                    }
                    return;
                }
                if (elytraSpamLeft > 0
                    && ++elytraSpamTimer >= Math.max(1, elytraSpamInterval.get())) {
                    elytraSpamTimer = 0;
                    elytraSpamLeft--;
                    if (elytraTarget != null && elytraTarget.isAlive()
                        && elytraTarget.distanceTo(mc.player) <= doublePopRange.get() + 1.0
                        && !mc.player.isOnGround()) {
                        elytraAttackOnce(elytraTarget);
                    }
                }
                if (elytraTicks >= windChargeDelay.get()) {
                    if (windChargeRescue.get() && !mc.player.isOnGround() && mc.player.fallDistance > 2) {
                        throwWindChargeAtGround();
                        rescueThrown = true;
                        elytraTicks = 0;
                        elytraState = ElytraState.Rescuing;
                    } else {
                        finishElytra();
                    }
                }
            }
            case Relaunching -> {
                elytraTicks++;
                boolean boosted = mc.player.getVelocity().y > 0.05;
                if (elytraTicks < 3 && !boosted) return;
                if (!restoreAndVerifyElytra()) {
                    elytraRestorePending = true;
                    elytraCooldown = 30;
                    resetElytra();
                    return;
                }
                if (elytraTicks <= 4) return;
                if (!fireElytraRocket()) {
                    elytraCooldown = 30;
                    resetElytra();
                    return;
                }
                if (elytraTarget == null || !elytraTarget.isAlive()) {
                    Entity next = elytraTargetFromLook();
                    if (next == null) {
                        finishElytra();
                        return;
                    }
                    elytraTarget = next;
                }
                elytraCooldown = 0;
                elytraDropped = false;
                elytraWeaponPrimed = false;
                elytraAttackConfirmed = false;
                elytraTicks = 0;
                elytraState = ElytraState.Dropping;
            }
            case Rescuing -> {
                elytraTicks++;
                if (mc.player.isOnGround() || elytraTicks > 40) finishElytra();
            }
        }
    }

    private Entity elytraTargetFromLook() {
        if (elytraCrosshairOnly.get()) {
            if (mc.crosshairTarget instanceof EntityHitResult hit && isValidTarget(hit.getEntity())) {
                return hit.getEntity();
            }
            return null;
        }
        return findTarget();
    }

    private boolean fireElytraRocket() {
        var rocket = InvUtils.find(Items.FIREWORK_ROCKET);
        if (!rocket.found()) return false;
        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(rocket.slot(), false)) return false;
        var result = mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        InvUtils.swap(previous, false);
        return result == ActionResult.SUCCESS || result == ActionResult.CONSUME;
    }

    /** Client-side unequip is immediate; the click packet is sent without waiting for a server ack. */
    private boolean dropElytraNow() {
        if (!instantUnequip.get() || !elytraChestplateSwap.get()) return false;
        int slot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.isIn(ItemTags.CHEST_ARMOR)) { slot = i; break; }
        }
        if (slot == -1) {
            for (int i = 9; i < mc.player.getInventory().size(); i++) {
                ItemStack stack = mc.player.getInventory().getStack(i);
                if (!stack.isEmpty() && stack.isIn(ItemTags.CHEST_ARMOR)) { slot = i; break; }
            }
        }
        if (slot == -1) return false;
        savedChestSlot = slot;
        savedChest = mc.player.getEquippedStack(EquipmentSlot.CHEST).copy();
        ItemStack chest = mc.player.getInventory().getStack(slot).copy();
        mc.player.equipStack(EquipmentSlot.CHEST, chest);
        // Mirror the swap locally so restoreElytra() can find the elytra before server ack.
        mc.player.getInventory().setStack(slot, savedChest.copy());
        InvUtils.move().from(slot).toArmor(2);
        chestEquipped = true;
        elytraRestorePending = true;
        return true;
    }

    /** Same-tick look + attribute swap + mace hit, aimed at the diving target. */
    private void elytraAimSmooth(Entity target) {
        if (target == null || mc.player == null) return;
        Vec3d aim = maceAimPoint(target);
        float yaw = (float) (aim != null ? Rotations.getYaw(aim) : Rotations.getYaw(target));
        float pitch = (float) (aim != null ? Rotations.getPitch(aim) : Rotations.getPitch(target, Target.Body));
        Rotations.rotate(yaw, pitch, Math.max(1, elytraRotationTicks.get()), () -> {});
    }

    private void elytraAimAt(Entity target) {
        if (target == null || mc.player == null) return;
        Vec3d aim = maceAimPoint(target);
        float yaw = (float) (aim != null ? Rotations.getYaw(aim) : Rotations.getYaw(target));
        float pitch = (float) (aim != null ? Rotations.getPitch(aim) : Rotations.getPitch(target, Target.Body));
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        mc.player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
            yaw, pitch, mc.player.isOnGround(), mc.player.horizontalCollision));
    }

    private void elytraStrike(Entity target) {
        if (!elytraAutoHit.get()) return;
        if (target == null || !target.isAlive() || mc.interactionManager == null) return;
        float oldYaw = mc.player.getYaw();
        float oldPitch = mc.player.getPitch();
        elytraAimAt(target);

        if (elytraHitMode.get() == ElytraHitMode.DensitySpam) {
            elytraSpamLeft = Math.max(1, elytraSpamHits.get()) - 1;
            elytraSpamTimer = 0;
            elytraAttackOnce(target);
            info("Elytra DensitySpam strike armed");
        } else {
            if (elytraAttributeSwap.get()) performSwap(target);
            elytraAttackOnce(target);
        }

        mc.player.setYaw(oldYaw);
        mc.player.setPitch(oldPitch);
    }

    private void elytraAttackOnce(Entity target) {
        if (target == null || !target.isAlive() || mc.interactionManager == null) return;
        if (!FriendManager.shouldAttack(target)) return;
        suppressSwap = true;
        mc.interactionManager.attackEntity(mc.player, target);
        mc.player.swingHand(Hand.MAIN_HAND);
        suppressSwap = false;
    }

    /** True only when a smash is actually deliverable, so we never look early. */
    private boolean readyToSlam() {
        if (mc.player == null || mc.player.isOnGround() || mc.player.isGliding()
            || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        if (mc.player.getVelocity().y >= 0) return false;
        return canSmash() || mc.player.fallDistance > slamThreshold.get();
    }

    /** Invalidate a pending strike callback when its target/attempt is gone. */
    private void cancelRotationStrike() {
        rotStrikeToken++;
        rotAttack = null;
    }

    /** Polar KillAura rotation pipeline: randomized per-tick turn speed, no instant snap. */
    private void requestRotation(double yaw, double pitch, RotationMode mode, Runnable attack) {
        if (mc.player == null) return;
        if (rotActive && Math.abs(MathHelper.wrapDegrees(yaw - rotTargetYaw)) < 1.0
            && Math.abs(pitch - rotTargetPitch) < 1.0) {
            // A pre-rotation may already be running. Never drop a real strike
            // callback just because the angles already match.
            if (attack != null) {
                int token = ++rotStrikeToken;
                Runnable wrapped = () -> {
                    if (token == rotStrikeToken) attack.run();
                };
                rotActive = false;
                rotAttack = null;
                int hold = Math.max(1, keepRotation.get() ? resetTicks.get() : 1);
                Rotations.rotate(rotTargetYaw, rotTargetPitch, hold, rotClientSide, wrapped);
            }
            return;
        }
        if (!polarRotations.get() || mode == RotationMode.None) {
            applyImmediateRotation(yaw, pitch, mode, attack);
            return;
        }

        double currentYaw = applyServerSide.get() ? Rotations.serverYaw : mc.player.getYaw();
        double currentPitch = applyServerSide.get() ? Rotations.serverPitch : mc.player.getPitch();
        double yawDiff = Math.abs(MathHelper.wrapDegrees(yaw - currentYaw));
        double pitchDiff = Math.abs(pitch - currentPitch);

        if (minRotationTiming.get() == MinRotationResetTiming.OnStart
            && yawDiff < minRotationDifference.get() && pitchDiff < minRotationDifference.get()) {
            applyImmediateRotation(yaw, pitch, mode, attack);
            return;
        }

        rotCurrentYaw = currentYaw;
        rotCurrentPitch = currentPitch;
        rotTargetYaw = yaw;
        rotTargetPitch = pitch;
        rotTick = 0;
        rotPrevYawDiff = Math.abs(MathHelper.wrapDegrees(yaw - rotCurrentYaw));
        rotPrevPitchDiff = Math.abs(pitch - rotCurrentPitch);
        rotClientSide = mode == RotationMode.Client && !applyServerSide.get();
        if (attack != null) {
            int token = ++rotStrikeToken;
            rotAttack = () -> {
                if (token == rotStrikeToken) attack.run();
            };
        } else {
            rotAttack = null;
        }
        rotActive = true;
    }

    private void applyImmediateRotation(double yaw, double pitch, RotationMode mode, Runnable attack) {
        Runnable callback = attack != null ? attack : () -> {};
        switch (mode) {
            case Silent -> Rotations.rotate(yaw, pitch, 100, true, callback);
            case Client -> {
                mc.player.setYaw((float) yaw);
                mc.player.setPitch((float) pitch);
                Rotations.rotate(yaw, pitch, 100, true, callback);
            }
            case None -> callback.run();
        }
    }

    @EventHandler
    private void onPolarRotationTick(TickEvent.Pre event) {
        if (!rotActive || mc.player == null) return;
        rotTick++;

        // SimulateShortStop: hold rotation still on some ticks, like FDP.
        if (simulateShortStop.get() && rotTick % 5 == 0) return;

        double yawDiff = MathHelper.wrapDegrees(rotTargetYaw - rotCurrentYaw);
        double pitchDiff = rotTargetPitch - rotCurrentPitch;

        double yawMin = Math.min(horizontalMin.get(), horizontalMax.get());
        double yawMax = Math.max(horizontalMin.get(), horizontalMax.get());
        double pitchMin = Math.min(verticalMin.get(), verticalMax.get());
        double pitchMax = Math.max(verticalMin.get(), verticalMax.get());
        if (legitimize.get()) {
            yawMax = Math.min(yawMax, 180);
            pitchMax = Math.min(pitchMax, 180);
        }

        double yawStep = ThreadLocalRandom.current().nextDouble(yawMin, Math.max(yawMin + 0.001, yawMax));
        double pitchStep = ThreadLocalRandom.current().nextDouble(pitchMin, Math.max(pitchMin + 0.001, pitchMax));
        if (legitimize.get()) {
            yawStep *= ThreadLocalRandom.current().nextDouble(0.9, 1.1);
            pitchStep *= ThreadLocalRandom.current().nextDouble(0.97, 1.03);
        }

        rotCurrentYaw = MathHelper.wrapDegrees(rotCurrentYaw
            + (Math.abs(yawDiff) <= yawStep ? yawDiff : Math.signum(yawDiff) * yawStep));
        rotCurrentPitch = MathHelper.clamp(rotCurrentPitch
            + (Math.abs(pitchDiff) <= pitchStep ? pitchDiff : Math.signum(pitchDiff) * pitchStep), -90, 90);

        Rotations.rotate(rotCurrentYaw, rotCurrentPitch, 1, rotClientSide, () -> {});

        double remainingYaw = Math.abs(MathHelper.wrapDegrees(rotTargetYaw - rotCurrentYaw));
        double remainingPitch = Math.abs(rotTargetPitch - rotCurrentPitch);
        boolean slowEnough = remainingYaw <= angleResetDifference.get() && remainingPitch <= angleResetDifference.get();
        boolean slowingDown = remainingYaw <= rotPrevYawDiff && remainingPitch <= rotPrevPitchDiff
            && (remainingYaw <= minRotationDifference.get() || remainingPitch <= minRotationDifference.get());
        rotPrevYawDiff = remainingYaw;
        rotPrevPitchDiff = remainingPitch;
        if (minRotationTiming.get() == MinRotationResetTiming.OnSlowDown && slowingDown) slowEnough = true;
        if (minRotationTiming.get() == MinRotationResetTiming.Always && slowEnough) {
            rotActive = false;
            Runnable attack = rotAttack;
            rotAttack = null;
            Rotations.rotate(rotTargetYaw, rotTargetPitch, 1, rotClientSide,
                attack != null ? attack : () -> {});
            return;
        }
        if (slowEnough || rotTick > 60) {
            rotActive = false;
            Runnable attack = rotAttack;
            rotAttack = null;
            int hold = Math.max(1, keepRotation.get() ? resetTicks.get() : 1);
            Rotations.rotate(rotTargetYaw, rotTargetPitch, hold, rotClientSide,
                attack != null ? attack : () -> {});
        }
    }

    /** Same rotation + callback + swap + attack sequence as a normal click. */
    private void strikeWithMode(Entity target, RotationMode mode, boolean slam) {
        Vec3d webPoint = maceAimPoint(target);
        double yaw = MathHelper.wrapDegrees(webPoint != null ? Rotations.getYaw(webPoint) : Rotations.getYaw(target));
        double pitch = webPoint != null ? Rotations.getPitch(webPoint) : Rotations.getPitch(target, Target.Body);
        armStrafe((float) yaw);

        Runnable attack = () -> {
            if (!isActive() || mc.player == null || mc.interactionManager == null) return;
            if (!target.isAlive() || !(slam ? webHittableForSlam(target) : webHittable(target))) return;
            if (!FriendManager.shouldAttack(target)) return;
            performSwap(target, slam);
            automatedAttackActive = true;
            suppressSwap = true;
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
            suppressSwap = false;
            automatedAttackActive = false;
            if (!slam && pendingAutoBreachTarget == target) {
                autoBreachCommitTarget = target;
                autoBreachCommitTick = mc.world.getTime();
                autoBreachCooldown = 4;
                pendingAutoBreachTarget = null;
            }
            if (slam) queueFallSpam(target);
        };

        requestRotation(yaw, pitch, mode, attack);
    }

    /** PrimeBot-style final aim validation using the exact jittered angles. */
    private boolean jitteredAimHits(Entity target, double yaw, double pitch) {
        if (mc.player == null || target == null) return false;
        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);
        float cosPitch = MathHelper.cos(pitchRad);
        Vec3d dir = new Vec3d(
            -MathHelper.sin(yawRad) * cosPitch,
            -MathHelper.sin(pitchRad),
            MathHelper.cos(yawRad) * cosPitch
        );
        Vec3d start = mc.player.getEyePos();
        Vec3d end = start.add(dir.multiply(targetRange.get() + 2.0));
        return target.getBoundingBox().expand(hitboxPadding.get()).raycast(start, end).isPresent();
    }

    private void strikeTarget(Entity target) {
        if (!readyToSlam()) return;
        Vec3d webPoint = maceAimPoint(target);
        double baseYaw = webPoint != null ? Rotations.getYaw(webPoint) : Rotations.getYaw(target);
        double basePitch = webPoint != null ? Rotations.getPitch(webPoint) : Rotations.getPitch(target, Target.Body);
        double error = Math.max(0.0, aimRandomness.get() * 2.0);
        double chosenYaw = baseYaw;
        double chosenPitch = basePitch;
        for (int i = 0; i < 8 && error > 0.0; i++) {
            double jitterYaw = baseYaw + ThreadLocalRandom.current().nextDouble(-error, error);
            double jitterPitch = basePitch + ThreadLocalRandom.current().nextDouble(-error, error);
            if (jitteredAimHits(target, jitterYaw, jitterPitch)) {
                chosenYaw = jitterYaw;
                chosenPitch = jitterPitch;
                break;
            }
        }
        float aimYaw = (float) chosenYaw;
        float aimPitch = (float) chosenPitch;
        armStrafe(aimYaw);

        Runnable attack = () -> {
            debugHit("callback-" + target.getId(), "rotation callback fired for " + target.getId());
            if (!strikeCommitValid(target, 0.0, true)) {
                debugHit("commit-" + target.getId(), "BLOCKED " + lastStrikeBlockReason + " target=" + target.getId()
                    + " fall=" + round1(mc.player.fallDistance) + " distance=" + round1(target.distanceTo(mc.player)));
                return;
            }
            armStrafe(aimYaw);
            performSwap(target);
            if (!holdingMace()) {
                debugHit("holding", "no mace in hand after swap");
                return;
            }
            if (!strikeCommitValid(target, 0.0, true)) {
                debugHit("commit2-" + target.getId(), "BLOCKED after swap " + lastStrikeBlockReason);
                return;
            }
            if (!jitteredAimHits(target, aimYaw, aimPitch)) {
                debugHit("aim-warn-" + target.getId(), "aim ray drifted; swinging anyway");
            }
            automatedAttackActive = true;
            suppressSwap = true;
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
            suppressSwap = false;
            automatedAttackActive = false;
            queueFallSpam(target);
            debugHit("attack-" + target.getId(), "client attack invoked for " + target.getId());
        };

        debugHit("rotation-request-" + target.getId(), "REQUEST target=" + target.getId()
            + " yaw=" + round1(aimYaw) + " pitch=" + round1(aimPitch) + " mode=" + rotationMode.get()
            + " rotActive=" + rotActive + " fall=" + round1(mc.player.fallDistance));
        requestRotation(aimYaw, aimPitch, rotationMode.get(), attack);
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
        if (chestEquipped) {
            if (!restoreAndVerifyElytra()) {
                elytraRestorePending = true;
                elytraCooldown = 30;
                resetElytra();
                return;
            }
            if (windChargeRescue.get() && !rescueThrown) throwWindChargeAtGround();
        }
        resetElytra();
        elytraCooldown = 30;
    }

    /** Equip a chestplate from the hotbar; this stops the elytra glide. */
    private boolean equipChestplate() {
        if (mc.player == null || mc.interactionManager == null) return false;
        int slot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (!stack.isEmpty() && stack.isIn(ItemTags.CHEST_ARMOR)) { slot = i; break; }
        }
        if (slot == -1) return false;

        savedChest = mc.player.getEquippedStack(EquipmentSlot.CHEST).copy();
        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slot, false)) { savedChest = null; return false; }
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        InvUtils.swap(previous, false);
        chestEquipped = true;
        return true;
    }

    /** Restore the saved elytra and only report success when it is actually equipped. */
    private boolean restoreAndVerifyElytra() {
        if (mc.player == null || mc.interactionManager == null) return false;
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (!chest.isEmpty() && chest.getItem() == Items.ELYTRA) {
            chestEquipped = false;
            savedChest = null;
            savedChestSlot = -1;
            elytraRestorePending = false;
            return true;
        }
        if (!chestEquipped && savedChest == null) {
            elytraRestorePending = false;
            return true;
        }
        restoreElytra();
        chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.isEmpty() || chest.getItem() != Items.ELYTRA) return false;
        chestEquipped = false;
        savedChest = null;
        savedChestSlot = -1;
        elytraRestorePending = false;
        return true;
    }

    private void restoreElytra() {
        if (mc.player == null || mc.interactionManager == null || savedChest == null) return;
        int slot = savedChestSlot;
        if (slot < 0 || slot >= mc.player.getInventory().size()
            || mc.player.getInventory().getStack(slot).isEmpty()) {
            slot = -1;
            for (int i = 0; i < mc.player.getInventory().size(); i++) {
                ItemStack stack = mc.player.getInventory().getStack(i);
                if (!stack.isEmpty() && stack.getItem() == savedChest.getItem()) { slot = i; break; }
            }
        }
        if (slot == -1) return;
        int previous = mc.player.getInventory().getSelectedSlot();
        if (!InvUtils.swap(slot, false)) return;
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        InvUtils.swap(previous, false);
        chestEquipped = false;
        savedChest = null;
        savedChestSlot = -1;
    }

    private void resetElytra() {
        elytraState = ElytraState.Idle;
        elytraRepeats = 0;
        elytraTarget = null;
        elytraTicks = 0;
        elytraAttackConfirmed = false;
        elytraDropped = false;
        elytraWeaponPrimed = false;
        elytraSpamLeft = 0;
        elytraSpamTimer = 0;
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

    private void debugHit(String key, String message) {
        if (!hitDebug.get()) return;
        long now = System.nanoTime();
        Long last = debugLastTick.get(key);
        if (last != null && (now - last) / 1_000_000L < 1000) return;
        debugLastTick.put(key, now);
        info("[Mace-Debug] " + message);
    }

    private static String round1(double value) {
        return String.format("%.1f", value);
    }

    private void resetFallTracking() {
        wasOnGround = true;
        peakFall = 0;
        landingGrace = 0;
    }

    // ── Smash detection & mace selection ──────────────────────────────────────

    /** PrimeBot-style commitment gate: every attack path must satisfy the same physical conditions. */
    private boolean strikeCommitValid(Entity target, double reachBonus, boolean requireFall) {
        String reason = strikeCommitReason(target, reachBonus, requireFall);
        lastStrikeBlockReason = reason == null ? "" : reason;
        return reason == null;
    }

    private String strikeCommitReason(Entity target, double reachBonus, boolean requireFall) {
        if (!isActive()) return "inactive";
        if (mc.player == null || mc.interactionManager == null || mc.world == null) return "missing_player_or_world";
        if (target == null || !target.isAlive()) return "target_dead";
        if (!FriendManager.shouldAttack(target)) return "target_friend";
        if (target.timeUntilRegen > 10) return "damage_window_closed(" + target.timeUntilRegen + ")";
        if (!webHittableForSlam(target)) return "target_web_blocked";
        if (mc.player.isOnGround()) return "grounded";
        if (mc.player.isGliding()) return "gliding";
        if (mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return "slowfall";
        double requiredFall = Math.max(1.5, slamThreshold.get());
        if (requireFall && mc.player.fallDistance < requiredFall) {
            return "insufficient_fall(" + round1(mc.player.fallDistance) + "<" + round1(requiredFall) + ")";
        }
        double reach = Math.min(4.5, targetRange.get() + 1.0 + reachBonus);
        double distance = target.distanceTo(mc.player);
        if (distance > reach) return "out_of_reach(" + round1(distance) + ">" + round1(reach) + ")";
        return null;
    }

    /** Re-check everything that can change while a smoothed rotation is converging. */
    private boolean slamStrikeValid(Entity target) {
        return isActive() && mc.player != null && mc.interactionManager != null && mc.world != null
            && target != null && target.isAlive()
            && (!mc.player.isOnGround() || landingGrace > 0)
            && target.distanceTo(mc.player) <= targetRange.get() + 1.0
            && webHittableForSlam(target)
            && FriendManager.shouldAttack(target);
    }

    /** The attribute swap only counts if the intended mace is actually in hand. */
    private boolean holdingMace() {
        if (mc.player == null) return false;
        return mc.player.getMainHandStack().getItem() instanceof MaceItem;
    }

    private boolean canSmash() {
        if (mc.player == null || mc.player.isGliding() || mc.player.hasStatusEffect(StatusEffects.SLOW_FALLING)) return false;
        if (mc.player.getVelocity().y >= 0) return false;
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

        if (!slam && breachOnGround.get()) {
            // Only swap when we actually own a Breach mace. A plain mace is
            // not a substitute - leave the current slot alone instead.
            return bestMace;
        }

        boolean preferEnchanted = slam && densityOnSlam.get();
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
