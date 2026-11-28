package com.asdunion.test;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.MathHelper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;

/**
 * Server-side Polar-style detector. Everything it checks is observable by a vanilla server:
 * movement angles, selected slot, damage events and the server's own gliding flag.
 *
 * The client runs the real Meteor "Mace" module from the add-on. No gameplay code is changed.
 */
public final class CombatPolarTestMod implements DedicatedServerModInitializer {
    static final String PLAYER = "AsdTestBot";

    // Ticks are counted from the moment the test player first appears on the server.
    private static final int BREACH_START = 80, BREACH_END = 180;
    private static final int SLAM_TP = 250, SLAM_START = 254, SLAM_END = 380;
    private static final int ELYTRA_TP = 420, FLY_START = 428, FLY_END = 520;
    private static final int ELYTRA_START = 435, ELYTRA_END = 620;
    private static final int FINISH = 660;
    private static final double REACH = 3.7;
    private static final float MAX_ANGLE_PER_TICK = 75.0f;

    static CombatPolarTestMod INSTANCE;

    private MinecraftServer server;
    private int tick;
    private int noPlayerTicks;
    private boolean finished;
    private boolean setup;
    private ArmorStandEntity target;

    private int flags;
    private int breachHits;
    private int slamHits;
    private int elytraHits;

    private float lastYaw;
    private float lastPitch;
    private int[] slotHistory = {0, 0};
    private int lastSlotChangeTick = -100;
    private int lastAttackTick = -100;

    private boolean flySeen;
    private boolean flyCleared;
    private boolean chestEquipped;

    private RegistryEntry<Enchantment> breachEntry;
    private RegistryEntry<Enchantment> densityEntry;

    private final String runId = Long.toString(System.currentTimeMillis());
    private final Path resultFile = Path.of(
        System.getenv().getOrDefault("COMBAT_RESULT_FILE", "/tmp/combat-results.txt"));

    @Override
    public void onInitializeServer() {
        INSTANCE = this;
        log("server harness initialized run=" + runId + " result=" + resultFile);

        CommandRegistrationCallback.EVENT.register(this::registerCommands);
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        ServerLivingEntityEvents.AFTER_DAMAGE.register(this::afterDamage);
    }

    private void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher,
                                  CommandRegistryAccess registryAccess,
                                  CommandManager.RegistrationEnvironment environment) {
        dispatcher.register(CommandManager.literal("combatsetup")
            .executes(ctx -> setup(ctx.getSource().getServer())));
        dispatcher.register(CommandManager.literal("combatslam")
            .executes(ctx -> teleport(ctx.getSource().getServer(), 4.5)));
        dispatcher.register(CommandManager.literal("combatelytra")
            .executes(ctx -> teleport(ctx.getSource().getServer(), 4.5)));
        dispatcher.register(CommandManager.literal("combatchest")
            .executes(ctx -> equipChest(ctx.getSource().getServer())));
    }

    private void dispatch(MinecraftServer s, String command) {
        s.getCommandManager().parseAndExecute(s.getCommandSource(), command);
    }

    // ── Server-authoritative loadout (through the command manager) ───────────

    private int setup(MinecraftServer s) {
        if (setup) return 1;
        ServerPlayerEntity p = s.getPlayerManager().getPlayer(PLAYER);
        if (p == null) return 0;

        this.server = s;
        Registry<Enchantment> enchantments = s.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT);
        breachEntry = enchantments.getEntry(enchantments.get(Enchantments.BREACH));
        densityEntry = enchantments.getEntry(enchantments.get(Enchantments.DENSITY));

        ItemStack spear = new ItemStack(Items.DIAMOND_SPEAR);
        ItemStack breach = new ItemStack(Items.MACE);
        breach.addEnchantment(breachEntry, 4);
        ItemStack density = new ItemStack(Items.MACE);
        density.addEnchantment(densityEntry, 5);

        var inv = p.getInventory();
        inv.setStack(0, spear);
        inv.setStack(1, breach);
        inv.setStack(2, density);
        inv.setStack(3, new ItemStack(Items.DIAMOND_CHESTPLATE));
        inv.setStack(4, new ItemStack(Items.FIREWORK_ROCKET, 16));
        inv.setSelectedSlot(0);
        p.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
        p.setHealth(p.getMaxHealth());

        // ~2 blocks directly in front of the player (yaw 0 faces +Z).
        ServerWorld world = (ServerWorld) p.getEntityWorld();
        ArmorStandEntity stand = new ArmorStandEntity(world, p.getX(), p.getY(), p.getZ() + 1.8);
        stand.setHealth(1000.0f);
        world.spawnEntity(stand);
        target = stand;

        lastYaw = p.getYaw();
        lastPitch = p.getPitch();
        slotHistory[0] = slotHistory[1] = inv.getSelectedSlot();
        setup = true;
        log("SETUP spear=1 breach=1 density=1 chestplate=1 rockets=16 elytra=1 target=" + stand.getUuid());
        return 1;
    }

    private int teleport(MinecraftServer s, double height) {
        if (target == null) return 0;
        ServerPlayerEntity p = s.getPlayerManager().getPlayer(PLAYER);
        if (p == null) return 0;
        // Keep the angles: the client rotates gradually so the server never sees a >75 deg jump.
        p.teleport((ServerWorld) p.getEntityWorld(), target.getX() + 0.15,
            target.getY() + height, target.getZ(), Set.of(), p.getYaw(), p.getPitch(), true);
        log("TELEPORT t=" + tick + " height=" + height + " pos=" + p.getX() + "," + p.getY() + "," + p.getZ());
        return 1;
    }

    private int equipChest(MinecraftServer s) {
        ServerPlayerEntity p = s.getPlayerManager().getPlayer(PLAYER);
        if (p == null) return 0;
        p.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        chestEquipped = true;
        log("CHEST equipped server-side t=" + tick + " gliding=" + p.isGliding());
        return 1;
    }

    // ── Tick loop: phase control + detector sampling ─────────────────────────

    private void tick(MinecraftServer s) {
        if (finished) return;
        ServerPlayerEntity p = s.getPlayerManager().getPlayer(PLAYER);
        if (p == null) {
            if (++noPlayerTicks == 1200) {
                violation("no player joined within 1200 ticks");
                finish();
            }
            return;
        }

        tick++;
        if (!setup) {
            dispatch(s, "combatsetup");
            return;
        }
        if (target == null || !target.isAlive()) {
            violation("target armorer stand missing or dead at t=" + tick);
            finish();
            return;
        }

        sampleRotation(p);
        sampleSlot(p);

        if (tick == BREACH_START) log("PHASE breach start");
        if (tick == BREACH_END && breachHits == 0) violation("breach window expired without a breach hit");
        if (tick == SLAM_TP) dispatch(s, "combatslam");
        if (tick == SLAM_START) log("PHASE slam start");
        if (tick == SLAM_END && slamHits == 0) violation("slam window expired without a density slam hit");
        if (tick == ELYTRA_TP) dispatch(s, "combatelytra");

        if (tick >= FLY_START && tick <= FLY_END) {
            if (p.isGliding() && !flySeen) {
                flySeen = true;
                log("FLY true t=" + tick + " (server authoritative)");
                dispatch(s, "combatchest");
            } else if (flySeen && !p.isGliding() && !flyCleared) {
                flyCleared = true;
                log("FLY false t=" + tick + " (chestplate stopped glide)");
            }
        }
        if (tick == FLY_END && !flySeen) violation("server never observed FallFlying=true");
        if (tick == ELYTRA_START) log("PHASE elytra start flySeen=" + flySeen + " flyCleared=" + flyCleared);
        if (tick == ELYTRA_END && elytraHits == 0) violation("elytra window expired without an elytra slam hit");

        if (tick % 50 == 0) {
            log("TICK " + tick + " slot=" + p.getInventory().getSelectedSlot()
                + " yaw=" + p.getYaw() + " pitch=" + p.getPitch()
                + " onGround=" + p.isOnGround() + " gliding=" + p.isGliding()
                + " hits=" + breachHits + "/" + slamHits + "/" + elytraHits);
        }

        if (tick >= FINISH || (breachHits > 0 && slamHits > 0 && elytraHits > 0)) finish();
    }

    private void sampleRotation(ServerPlayerEntity p) {
        float yaw = p.getYaw();
        float pitch = p.getPitch();
        float dyaw = Math.abs(MathHelper.wrapDegrees(yaw - lastYaw));
        float dpitch = Math.abs(pitch - lastPitch);
        if (dyaw > MAX_ANGLE_PER_TICK || dpitch > MAX_ANGLE_PER_TICK) {
            violation("rotation t=" + tick + " dyaw=" + dyaw + " dpitch=" + dpitch
                + " (limit " + MAX_ANGLE_PER_TICK + ")");
        }
        lastYaw = yaw;
        lastPitch = pitch;
    }

    /** Flags A -> B -> A within two ticks: a redundant duplicate slot change. */
    private void sampleSlot(ServerPlayerEntity p) {
        int slot = p.getInventory().getSelectedSlot();
        if (slot == slotHistory[0]) return;
        int previous = slotHistory[0];
        int older = slotHistory[1];
        if (slot == older && tick - lastSlotChangeTick <= 2) {
            violation("slot-duplicate t=" + tick + " " + older + "->" + previous + "->" + slot);
        }
        slotHistory[1] = previous;
        slotHistory[0] = slot;
        lastSlotChangeTick = tick;
        log("SLOT t=" + tick + " " + previous + "->" + slot);
    }

    /**
     * Captured at the exact server damage event, not at the end of a tick, so the held item,
     * position and gliding state are the ones the server actually used for the hit.
     */
    private void afterDamage(net.minecraft.entity.LivingEntity entity, DamageSource source,
                             float amount, float taken, boolean blocked) {
        if (INSTANCE == null || INSTANCE.finished || !INSTANCE.setup) return;
        if (entity != INSTANCE.target) return;
        if (!(source.getAttacker() instanceof ServerPlayerEntity p)) return;
        if (!PLAYER.equals(p.getName().getString())) return;

        int t = INSTANCE.tick;
        ItemStack held = p.getMainHandStack();
        boolean breach = isEnchanted(held, INSTANCE.breachEntry);
        boolean density = isEnchanted(held, INSTANCE.densityEntry);
        boolean onGround = p.isOnGround();
        boolean gliding = p.isGliding();
        double distance = p.distanceTo(entity);
        double fall = p.fallDistance;
        double vy = p.getVelocity().y;

        INSTANCE.log("ATTACK t=" + t + " breach=" + breach + " density=" + density
            + " ground=" + onGround + " fly=" + gliding
            + " dist=" + String.format("%.2f", distance)
            + " fall=" + String.format("%.2f", fall)
            + " vy=" + String.format("%.2f", vy)
            + " slot=" + p.getInventory().getSelectedSlot() + " dmg=" + amount);

        if (distance > REACH) {
            INSTANCE.violation("reach t=" + t + " dist=" + distance + " (limit " + REACH + ")");
        }
        if (gliding) {
            INSTANCE.violation("attack-while-flying t=" + t);
        }
        if (t - INSTANCE.lastAttackTick < 2 && !INSTANCE.spamExempt(t, p, fall, vy, gliding)) {
            INSTANCE.violation("attack-timing t=" + t + " delta=" + (t - INSTANCE.lastAttackTick));
        }
        INSTANCE.lastAttackTick = t;

        if (t >= BREACH_START && t <= BREACH_END && onGround && breach && !gliding) {
            INSTANCE.breachHits++;
            INSTANCE.log("HIT breach t=" + t + " count=" + INSTANCE.breachHits);
        }
        if (t >= SLAM_START && t <= SLAM_END && !onGround && density && fall > 1.5 && !gliding) {
            INSTANCE.slamHits++;
            INSTANCE.log("HIT slam t=" + t + " count=" + INSTANCE.slamHits);
        }
        if (t >= ELYTRA_START && t <= ELYTRA_END && !onGround && density && !gliding
            && INSTANCE.flySeen && INSTANCE.flyCleared && INSTANCE.chestEquipped) {
            INSTANCE.elytraHits++;
            INSTANCE.log("HIT elytra t=" + t + " count=" + INSTANCE.elytraHits);
        }

        // Keep the target alive across all three phases; damage is already recorded above.
        entity.setHealth(entity.getMaxHealth());
    }

    private boolean spamExempt(int t, ServerPlayerEntity p, double fall, double vy, boolean gliding) {
        boolean slamWindow = (t >= SLAM_START && t <= SLAM_END) || (t >= ELYTRA_START && t <= ELYTRA_END);
        return slamWindow && !p.isOnGround() && fall > 1.5 && vy < -4.0 && !gliding;
    }

    private static boolean isEnchanted(ItemStack stack, RegistryEntry<Enchantment> enchantment) {
        return !stack.isEmpty() && EnchantmentHelper.getLevel(enchantment, stack) > 0;
    }

    // ── Result / logging ─────────────────────────────────────────────────────

    private void violation(String reason) {
        flags++;
        log("VIOLATION flags=" + flags + " reason=" + reason);
    }

    private void finish() {
        if (finished) return;
        boolean pass = flags == 0 && breachHits > 0 && slamHits > 0 && elytraHits > 0;
        log("RESULT " + (pass ? "PASS" : "FAIL")
            + " flags=" + flags
            + " breach=" + (breachHits > 0 ? 1 : 0)
            + " slam=" + (slamHits > 0 ? 1 : 0)
            + " elytra=" + (elytraHits > 0 ? 1 : 0)
            + " run=" + runId);
        finished = true;
    }

    private void log(String message) {
        String line = "[COMBAT-TEST] " + message;
        System.out.println(line);
        try {
            Files.writeString(resultFile, line + System.lineSeparator(),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }
}
