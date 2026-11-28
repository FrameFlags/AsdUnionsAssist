package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.world.World;

/** Silent, pop-triggered totem refill using packet-only inventory clicks. */
public class AutoTotem extends Module {
    private enum State { IDLE, WAITING, MOVE_SENT }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> strict = sgGeneral.add(new BoolSetting.Builder()
        .name("strict")
        .description("Wait the full pop delay after a real pop. Any empty offhand is still refilled.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> initialEquip = sgGeneral.add(new BoolSetting.Builder()
        .name("initial-equip")
        .description("Equip one totem on enable/join so strict mode is not deadlocked before the first pop.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> popDelay = sgGeneral.add(new IntSetting.Builder()
        .name("pop-delay")
        .description("Ticks to wait after a pop before moving the next totem. Lets the server finish the consumption slot update.")
        .defaultValue(8)
        .min(0)
        .max(60)
        .sliderRange(0, 30)
        .build()
    );

    private final Setting<Integer> moveDelay = sgGeneral.add(new IntSetting.Builder()
        .name("move-delay")
        .description("Ticks between moves. Prevents a second click going out before the first round trip completes.")
        .defaultValue(3)
        .min(0)
        .max(40)
        .sliderRange(0, 20)
        .build()
    );

    private final Setting<Integer> confirmTimeout = sgGeneral.add(new IntSetting.Builder()
        .name("confirm-timeout")
        .description("Ticks to wait for the offhand to show the totem after a move before retrying.")
        .defaultValue(20)
        .min(1)
        .max(100)
        .sliderRange(1, 60)
        .build()
    );

    private final Setting<Boolean> silent = sgGeneral.add(new BoolSetting.Builder()
        .name("silent")
        .description("Send inventory clicks as packets without opening the GUI. Off adds an extra tick between steps.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Log pop detection and totem moves.")
        .defaultValue(false)
        .build()
    );

    private State state = State.IDLE;
    private int countdown;
    private int waitTicks;
    private int cooldown;
    private boolean lastHadTotem;
    private int lastTotemCount;
    private float lastHealth;
    private boolean needInitialEquip;
    private World lastWorld;
    private PlayerEntity lastPlayer;

    public AutoTotem() {
        super(AsdUnionsAssist.CATEGORY, "auto-totem",
            "Silently keeps a totem in the offhand; strict mode refills it with a delay after every real pop.");
    }

    @Override
    public void onActivate() {
        resetTracking();
        needInitialEquip = initialEquip.get();
        warning("Turn off Meteor's AutoTotem and AutoLegitTotem; this module handles the offhand itself.");
    }

    @Override
    public void onDeactivate() {
        state = State.IDLE;
        countdown = 0;
        waitTicks = 0;
        cooldown = 0;
        needInitialEquip = false;
        resetTracking();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) {
            resetTracking();
            return;
        }
        if (mc.world != lastWorld || mc.player != lastPlayer) {
            resetTracking();
            lastWorld = mc.world;
            lastPlayer = mc.player;
            if (initialEquip.get()) needInitialEquip = true;
        }
        if (!mc.player.isAlive()) {
            state = State.IDLE;
            resetTracking();
            return;
        }
        if (cooldown > 0) cooldown--;

        boolean hasTotem = InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING);
        int count = countTotems();
        float health = mc.player.getHealth() + mc.player.getAbsorptionAmount();

        // Detection runs even when a screen is open; only the click itself is gated.
        boolean popped = lastHadTotem && !hasTotem && count == lastTotemCount - 1;
        if (popped) {
            state = State.WAITING;
            countdown = popDelay.get() + (silent.get() ? 0 : 1);
            log("totem pop detected, waiting " + countdown + " ticks");
        }

        lastHadTotem = hasTotem;
        lastTotemCount = count;
        lastHealth = health;

        if (hasTotem) {
            state = State.IDLE;
            needInitialEquip = false;
            waitTicks = 0;
            return;
        }

        // Keep the offhand topped up regardless of how the totem was lost.
        // Strict mode only controls how long we wait before the move.
        boolean hasInventoryTotem = InvUtils.find(Items.TOTEM_OF_UNDYING).found();
        if (state == State.IDLE && cooldown == 0 && hasInventoryTotem) {
            state = State.WAITING;
            countdown = needInitialEquip
                ? Math.max(1, popDelay.get() / 2)
                : strict.get() ? Math.max(2, popDelay.get() / 2) : 1;
        }

        if (state == State.WAITING && countdown-- <= 0) {
            if (mc.currentScreen == null) {
                attemptMove();
            } else {
                countdown = 1;
            }
        } else if (state == State.MOVE_SENT) {
            waitTicks++;
            if (waitTicks > confirmTimeout.get()) {
                log("move not confirmed in time, retrying");
                state = State.IDLE;
                cooldown = moveDelay.get() * 2;
                waitTicks = 0;
            }
        }
    }

    private void attemptMove() {
        // The offhand or inventory may have changed while we were waiting.
        if (InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
            state = State.IDLE;
            waitTicks = 0;
            return;
        }
        var totem = InvUtils.find(Items.TOTEM_OF_UNDYING);
        if (!totem.found() || totem.count() <= 0) {
            state = State.IDLE;
            cooldown = moveDelay.get() * 3;
            log("no totem left in inventory");
            return;
        }

        InvUtils.move().from(totem.slot()).toOffhand();
        state = State.MOVE_SENT;
        waitTicks = 0;
        cooldown = moveDelay.get() + (silent.get() ? 0 : 1);
        log("moved totem from slot " + totem.slot() + " to offhand");
    }

    private int countTotems() {
        int count = 0;
        var inv = mc.player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            if (inv.getStack(i).getItem() == Items.TOTEM_OF_UNDYING) {
                count += inv.getStack(i).getCount();
            }
        }
        if (mc.player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING) {
            count += mc.player.getOffHandStack().getCount();
        }
        return count;
    }

    private void resetTracking() {
        lastHadTotem = false;
        lastTotemCount = countTotemsSafe();
        lastHealth = 0;
        state = State.IDLE;
        countdown = 0;
        waitTicks = 0;
    }

    private int countTotemsSafe() {
        if (mc.player == null) return 0;
        int count = 0;
        var inv = mc.player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            if (inv.getStack(i).getItem() == Items.TOTEM_OF_UNDYING) count += inv.getStack(i).getCount();
        }
        if (mc.player.getOffHandStack().getItem() == Items.TOTEM_OF_UNDYING) {
            count += mc.player.getOffHandStack().getCount();
        }
        return count;
    }

    private void log(String message) {
        if (debug.get()) info("[AutoTotem] " + message);
    }

    @Override
    public String getInfoString() {
        return state == State.IDLE ? "" : state.name().toLowerCase();
    }
}
