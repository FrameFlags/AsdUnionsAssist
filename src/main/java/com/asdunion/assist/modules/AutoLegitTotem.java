package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

public class AutoLegitTotem extends Module {
    public enum Mode {
        Smart,
        Strict
    }

    private static final int IDLE = 0;
    private static final int MOVE_TO_HOTBAR = 1;
    private static final int HOLD = 2;
    private static final int SWAP_OFFHAND = 3;
    private static final int RESTORE = 4;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Smart: hold a totem only when you could die. Strict: always hold one.")
        .defaultValue(Mode.Smart)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks between each step of the sequence. A small delay looks more human and lets the server keep up.")
        .defaultValue(2)
        .min(0)
        .max(20)
        .sliderRange(0, 10)
        .build()
    );

    private final Setting<Integer> health = sgGeneral.add(new IntSetting.Builder()
        .name("health")
        .description("Smart mode: hold a totem when your effective health drops to this value.")
        .defaultValue(10)
        .min(0)
        .max(36)
        .sliderRange(0, 36)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> explosion = sgGeneral.add(new BoolSetting.Builder()
        .name("explosion")
        .description("Smart mode: count possible explosion damage when deciding whether to hold a totem.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> fall = sgGeneral.add(new BoolSetting.Builder()
        .name("fall")
        .description("Smart mode: count possible fall damage when deciding whether to hold a totem.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Boolean> elytra = sgGeneral.add(new BoolSetting.Builder()
        .name("elytra")
        .description("Smart mode: always hold a totem while gliding with an elytra.")
        .defaultValue(true)
        .visible(() -> mode.get() == Mode.Smart)
        .build()
    );

    private final Setting<Integer> retryDelay = sgGeneral.add(new IntSetting.Builder()
        .name("retry-delay")
        .description("Ticks to wait before trying again after the sequence is interrupted or rejected.")
        .defaultValue(40)
        .min(0)
        .max(200)
        .sliderRange(0, 100)
        .build()
    );

    private int step = IDLE;
    private int timer;
    private int stepAge;
    private int cooldown;
    private int restoreWait;
    private boolean pendingAbort;
    private int pendingAbortCooldown;
    private int totemSlot = -1;
    private int hotbarSlot = -1;
    private boolean displaced;
    private boolean movedToHotbar;
    private PlayerEntity trackedPlayer;

    public AutoLegitTotem() {
        super(AsdUnionsAssist.CATEGORY, "auto-legit-totem",
            "Meteor-style smart auto totem that equips it like a player: move to hotbar, hold it, swap to offhand, restore your item.");
    }

    @Override
    public void onActivate() {
        warning("Leave Meteor's built-in AutoTotem off; this module replaces its smart logic and equips the totem with a hold-then-swap sequence.");
    }

    @Override
    public void onDeactivate() {
        reset();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            reset();
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        if (!mc.player.isAlive() || (trackedPlayer != null && mc.player != trackedPlayer)) {
            reset(retryDelay.get());
            return;
        }

        // Inventory clicks and hand swaps must not run while a screen is open: they
        // would be sent against the wrong container sync id. Remember that we owe an
        // undo and run it on the first tick after the screen closes.
        if (mc.currentScreen != null) {
            if (step != IDLE) {
                pendingAbort = true;
                pendingAbortCooldown = retryDelay.get();
            }
            return;
        }
        if (pendingAbort) {
            pendingAbort = false;
            abort(pendingAbortCooldown);
            return;
        }

        FindItemResult totem = InvUtils.find(Items.TOTEM_OF_UNDYING);
        if (!totem.found() || totem.count() <= 0) {
            if (step != IDLE) abort(retryDelay.get());
            return;
        }
        if (!shouldHoldTotem()) {
            if (step != IDLE) abort(retryDelay.get());
            return;
        }
        // At RESTORE a totem in the offhand is the expected result of our own swap,
        // not an interruption - that case must be allowed to reach the restore step.
        if (step != RESTORE && InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
            if (step != IDLE) abort();
            return;
        }

        if (step == IDLE) {
            begin(totem);
            if (step == IDLE) cooldown = retryDelay.get();
            return;
        }

        if (++stepAge > 200 || !stateStillValid()) {
            abort(retryDelay.get());
            return;
        }
        if (timer-- > 0) return;

        switch (step) {
            case MOVE_TO_HOTBAR -> {
                // Totem goes into the chosen hotbar slot; the item that was there
                // is displaced into the totem's old inventory slot.
                if (totemSlot != -1) {
                    InvUtils.move().from(totemSlot).to(hotbarSlot);
                    movedToHotbar = true;
                }
                step = HOLD;
                timer = delay.get();
            }
            case HOLD -> {
                // Press the number key: select the slot so we are visibly holding the totem.
                if (!InvUtils.swap(hotbarSlot, false)) {
                    abort(retryDelay.get());
                    return;
                }
                step = SWAP_OFFHAND;
                timer = delay.get();
            }
            case SWAP_OFFHAND -> {
                if (InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
                    abort();
                    return;
                }
                // Same packet vanilla sends when you press F: held item <-> offhand.
                mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                    PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ORIGIN,
                    Direction.DOWN
                ));
                step = RESTORE;
                timer = delay.get();
            }
            case RESTORE -> {
                // Wait for the server to confirm the totem actually reached the offhand
                // before touching the inventory again. If the swap was rejected, undo the
                // move rather than leaving the player's items scrambled.
                if (!InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
                    if (++restoreWait > 40) abort(retryDelay.get());
                    return;
                }

                if (displaced && totemSlot != -1) {
                    // Displaced item comes back to the hotbar slot; the old offhand item
                    // (if any) ends up in the totem's old inventory slot.
                    InvUtils.move().from(totemSlot).to(hotbarSlot);
                } else if (totemSlot != -1) {
                    // The slot was empty: put whatever the offhand held back into storage.
                    InvUtils.move().from(hotbarSlot).to(totemSlot);
                }
                reset();
            }
            default -> reset();
        }
    }

    /** Decide where to start the sequence and remember what must be restored. */
    private void begin(FindItemResult totem) {
        var inv = mc.player.getInventory();
        int selected = inv.getSelectedSlot();
        trackedPlayer = mc.player;

        if (totem.isHotbar()) {
            hotbarSlot = totem.slot();
            totemSlot = -1;
            displaced = false;
            // Already in a hotbar slot: hold it first, unless it is already in hand,
            // in which case a plain F-swap is exactly what a player would do.
            step = hotbarSlot == selected ? SWAP_OFFHAND : HOLD;
        } else {
            hotbarSlot = pickHotbarSlot(selected);
            if (hotbarSlot == -1) return;
            totemSlot = totem.slot();
            displaced = !inv.getStack(hotbarSlot).isEmpty();
            step = MOVE_TO_HOTBAR;
        }

        timer = delay.get();
        stepAge = 0;
    }

    /** Prefer replacing an item the player is not holding; fall back to an empty slot. */
    private int pickHotbarSlot(int selected) {
        var inv = mc.player.getInventory();
        int occupied = -1;
        int empty = -1;
        for (int i = 0; i < 9; i++) {
            if (i == selected) continue;
            ItemStack stack = inv.getStack(i);
            if (stack.getItem() == Items.TOTEM_OF_UNDYING) continue;
            if (stack.isEmpty()) {
                if (empty == -1) empty = i;
            } else if (occupied == -1) {
                occupied = i;
            }
        }
        return occupied != -1 ? occupied : empty;
    }

    /** Abort if the player changed something we depend on while the sequence is running. */
    private boolean stateStillValid() {
        if (mc.player == null) return false;
        var inv = mc.player.getInventory();
        if (hotbarSlot < 0 || hotbarSlot > 8) return false;

        switch (step) {
            case MOVE_TO_HOTBAR -> {
                if (totemSlot < 0 || totemSlot > 35) return false;
                FindItemResult t = InvUtils.find(Items.TOTEM_OF_UNDYING);
                return t.found() && t.slot() == totemSlot;
            }
            case HOLD, SWAP_OFFHAND -> {
                return inv.getSelectedSlot() == hotbarSlot
                    && inv.getStack(hotbarSlot).getItem() == Items.TOTEM_OF_UNDYING;
            }
            case RESTORE -> {
                // The held slot now contains the old offhand item, so the totem check
                // happens in the RESTORE case itself.
                return inv.getSelectedSlot() == hotbarSlot;
            }
            default -> {
                return false;
            }
        }
    }

    /** Mirrors Meteor's Smart/Strict AutoTotem decision without touching its internals. */
    private boolean shouldHoldTotem() {
        if (mode.get() == Mode.Strict) return true;
        if (mc.player == null) return false;

        float effectiveHealth = mc.player.getHealth() + mc.player.getAbsorptionAmount()
            - PlayerUtils.possibleHealthReductions(explosion.get(), fall.get());
        if (effectiveHealth <= health.get()) return true;

        return elytra.get()
            && mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA
            && mc.player.isGliding();
    }

    /**
     * Abort an in-flight sequence. If the totem was moved into the hotbar but the
     * offhand swap never happened, put everything back where it was so the player's
     * layout is untouched. A successful swap is left alone - RESTORE owns that state.
     */
    private void abort(int cooldownTicks) {
        if (mc.player != null && mc.currentScreen == null && totemSlot != -1 && hotbarSlot != -1) {
            if (step == RESTORE && InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
                // The swap landed but we were interrupted before finishing: still
                // put the hotbar back instead of leaving the player's item displaced.
                if (displaced) InvUtils.move().from(totemSlot).to(hotbarSlot);
                else InvUtils.move().from(hotbarSlot).to(totemSlot);
            } else if (movedToHotbar
                && mc.player.getInventory().getStack(hotbarSlot).getItem() == Items.TOTEM_OF_UNDYING) {
                // Swap never happened: undo the move that put the totem in the hotbar.
                InvUtils.move().from(totemSlot).to(hotbarSlot);
            }
        }
        reset(cooldownTicks);
    }

    private void abort() {
        abort(0);
    }

    private void reset() {
        reset(0);
    }

    private void reset(int cooldownTicks) {
        step = IDLE;
        timer = 0;
        stepAge = 0;
        cooldown = cooldownTicks;
        restoreWait = 0;
        pendingAbort = false;
        pendingAbortCooldown = 0;
        totemSlot = -1;
        hotbarSlot = -1;
        displaced = false;
        movedToHotbar = false;
        trackedPlayer = null;
    }

    @Override
    public String getInfoString() {
        return step == IDLE ? "" : "step " + step;
    }
}
