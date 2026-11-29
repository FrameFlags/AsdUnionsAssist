package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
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
import net.minecraft.world.World;

/** Rebuilt legit auto totem: move -> hold -> F-swap -> confirm -> restore. */
public class AutoLegitTotem extends Module {
    public enum Mode { Smart, Strict }

    private enum Step { IDLE, WAIT, MOVE_TO_HOTBAR, SELECT_HOTBAR, SWAP_OFFHAND, CONFIRM_OFFHAND }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Strict: always hold a totem. Smart: only when health is low or gliding.")
        .defaultValue(Mode.Strict)
        .build()
    );

    private final Setting<Integer> health = sgGeneral.add(new IntSetting.Builder()
        .name("health")
        .description("Smart mode: hold a totem when effective health is at or below this value.")
        .defaultValue(10)
        .min(0).max(36).sliderRange(0, 36)
        .build()
    );

    private final Setting<Integer> popDelay = sgGeneral.add(new IntSetting.Builder()
        .name("pop-delay")
        .description("Ticks to wait after a pop before starting the equip sequence (avoids ghost totems).")
        .defaultValue(8)
        .min(0).max(60).sliderRange(0, 30)
        .build()
    );

    private final Setting<Integer> stepDelay = sgGeneral.add(new IntSetting.Builder()
        .name("step-delay")
        .description("Ticks between each step of the legit sequence.")
        .defaultValue(2)
        .min(0).max(20).sliderRange(0, 10)
        .build()
    );

    private final Setting<Integer> confirmTimeout = sgGeneral.add(new IntSetting.Builder()
        .name("confirm-timeout")
        .description("Ticks to wait for the server to confirm the totem reached the offhand.")
        .defaultValue(20)
        .min(1).max(100).sliderRange(1, 60)
        .build()
    );

    private final Setting<Integer> retryDelay = sgGeneral.add(new IntSetting.Builder()
        .name("retry-delay")
        .description("Ticks to wait after an interrupted or failed sequence.")
        .defaultValue(30)
        .min(0).max(200).sliderRange(0, 100)
        .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Log sequence steps.")
        .defaultValue(false)
        .build()
    );

    private Step step = Step.IDLE;
    private int timer;
    private int confirmTicks;
    private int cooldown;
    private int totemSlot = -1;
    private int hotbarSlot = -1;
    private boolean displaced;
    private boolean movedToHotbar;
    private boolean swapped;
    private boolean hadTotem;
    private int lastCount;
    private boolean needInitial;
    private World lastWorld;
    private PlayerEntity lastPlayer;

    public AutoLegitTotem() {
        super(AsdUnionsAssist.CATEGORY, "auto-legit-totem",
            "Equips a totem the legit way: move to hotbar, hold it, press F to swap to offhand, then restore your items.");
    }

    @Override
    public void onActivate() {
        Module prime = Modules.get().get(AutoTotem.class);
        if (prime != null && prime.isActive()) {
            prime.toggle();
            warning("Disabled AutoTotem; the legacy sequence cannot run alongside it.");
        }
        warning("Turn off Meteor's AutoTotem; this module owns the offhand.");
        resetTracking();
        needInitial = true;
    }

    @Override
    public void onDeactivate() {
        undoIfNeeded();
        reset();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) {
            resetTracking();
            return;
        }
        if (mc.world != lastWorld || mc.player != lastPlayer) {
            undoIfNeeded();
            resetTracking();
            lastWorld = mc.world;
            lastPlayer = mc.player;
            needInitial = true;
        }
        if (!mc.player.isAlive()) {
            resetTracking();
            return;
        }
        if (cooldown > 0) cooldown--;

        boolean hasTotem = InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING);
        int count = countTotems();

        // Pop detection must run before any screen-open gate.
        boolean popped = hadTotem && !hasTotem && count == lastCount - 1;
        hadTotem = hasTotem;
        lastCount = count;

        if (popped) {
            undoIfNeeded();
            step = Step.WAIT;
            timer = popDelay.get();
            log("pop detected, restarting equip sequence after " + timer + " ticks");
        }

        if (mc.currentScreen != null) {
            if (step != Step.IDLE) {
                undoIfNeeded();
                reset(retryDelay.get());
            }
            return;
        }

        if (hasTotem && step != Step.CONFIRM_OFFHAND) {
            if (step != Step.IDLE) reset();
            return;
        }

        if (step == Step.IDLE) {
            if (cooldown > 0 || !shouldHold()) return;
            FindItemResult totem = InvUtils.find(Items.TOTEM_OF_UNDYING);
            if (!totem.found() || totem.count() <= 0) {
                cooldown = retryDelay.get();
                return;
            }
            if (!begin(totem)) {
                cooldown = retryDelay.get();
                return;
            }
        }

        if (step == Step.WAIT) {
            if (timer-- <= 0) {
                step = nextAfterWait();
                timer = stepDelay.get();
            }
            return;
        }
        if (timer-- > 0) return;

        switch (step) {
            case MOVE_TO_HOTBAR -> {
                if (totemSlot < 0 || hotbarSlot < 0) { fail(); return; }
                InvUtils.move().from(totemSlot).to(hotbarSlot);
                movedToHotbar = true;
                step = Step.SELECT_HOTBAR;
                timer = stepDelay.get();
                log("moved totem from " + totemSlot + " to hotbar " + hotbarSlot);
            }
            case SELECT_HOTBAR -> {
                if (!InvUtils.swap(hotbarSlot, false)) { fail(); return; }
                step = Step.SWAP_OFFHAND;
                timer = stepDelay.get();
                log("holding totem in hotbar " + hotbarSlot);
            }
            case SWAP_OFFHAND -> {
                mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                    PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ORIGIN, Direction.DOWN));
                swapped = true;
                step = Step.CONFIRM_OFFHAND;
                confirmTicks = 0;
                timer = stepDelay.get();
                log("sent F-swap to offhand");
            }
            case CONFIRM_OFFHAND -> {
                if (++confirmTicks < confirmTimeout.get() && !InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) {
                    timer = 1;
                    return;
                }
                if (!InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING)) { fail(); return; }
                // Totem is confirmed offhand; put the displaced hotbar item back.
                if (displaced && totemSlot >= 0) InvUtils.move().from(totemSlot).to(hotbarSlot);
                else if (totemSlot >= 0) InvUtils.move().from(hotbarSlot).to(totemSlot);
                log("totem confirmed in offhand, inventory restored");
                swapped = false;
                movedToHotbar = false;
                reset();
            }
            default -> reset();
        }
    }

    /** Store the target slots and the wait step chosen after a pop. */
    private boolean begin(FindItemResult totem) {
        var inv = mc.player.getInventory();
        int selected = inv.getSelectedSlot();
        needInitial = false;

        if (totem.isHotbar()) {
            hotbarSlot = totem.slot();
            totemSlot = -1;
            displaced = false;
            movedToHotbar = false;
            step = selected == hotbarSlot ? Step.SWAP_OFFHAND : Step.SELECT_HOTBAR;
        } else {
            hotbarSlot = pickHotbarSlot(selected);
            if (hotbarSlot < 0) return false;
            totemSlot = totem.slot();
            displaced = !inv.getStack(hotbarSlot).isEmpty();
            movedToHotbar = false;
            step = Step.MOVE_TO_HOTBAR;
        }
        timer = stepDelay.get();
        confirmTicks = 0;
        return true;
    }

    private Step nextAfterWait() {
        var inv = mc.player.getInventory();
        FindItemResult totem = InvUtils.find(Items.TOTEM_OF_UNDYING);
        if (!totem.found()) return Step.IDLE;
        if (totem.isHotbar()) {
            hotbarSlot = totem.slot();
            totemSlot = -1;
            displaced = false;
            return inv.getSelectedSlot() == hotbarSlot ? Step.SWAP_OFFHAND : Step.SELECT_HOTBAR;
        }
        hotbarSlot = pickHotbarSlot(inv.getSelectedSlot());
        if (hotbarSlot < 0) return Step.IDLE;
        totemSlot = totem.slot();
        displaced = !inv.getStack(hotbarSlot).isEmpty();
        return Step.MOVE_TO_HOTBAR;
    }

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

    private boolean shouldHold() {
        if (mode.get() == Mode.Strict) return true;
        if (mc.player == null) return false;
        float effective = mc.player.getHealth() + mc.player.getAbsorptionAmount()
            - PlayerUtils.possibleHealthReductions(false, true);
        if (effective <= health.get()) return true;
        return mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA && mc.player.isGliding();
    }

    private void undoIfNeeded() {
        if (mc.player == null || mc.currentScreen != null) return;
        var inv = mc.player.getInventory();
        if (swapped && InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING) && hotbarSlot >= 0) {
            // Swap landed: press F again to put the held item back into the offhand.
            mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
            swapped = false;
        }
        if (movedToHotbar && totemSlot >= 0 && hotbarSlot >= 0
            && inv.getStack(hotbarSlot).getItem() == Items.TOTEM_OF_UNDYING) {
            InvUtils.move().from(hotbarSlot).to(totemSlot);
            movedToHotbar = false;
        }
    }

    private void fail() {
        undoIfNeeded();
        reset(retryDelay.get());
    }

    private int countTotems() {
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

    private void resetTracking() {
        hadTotem = mc.player != null && InvUtils.testInOffHand(Items.TOTEM_OF_UNDYING);
        lastCount = mc.player == null ? 0 : countTotems();
    }

    private void reset() { reset(0); }

    private void reset(int cooldownTicks) {
        step = Step.IDLE;
        timer = 0;
        confirmTicks = 0;
        cooldown = cooldownTicks;
        totemSlot = -1;
        hotbarSlot = -1;
        displaced = false;
        movedToHotbar = false;
        swapped = false;
    }

    private void log(String message) {
        if (debug.get()) info("[AutoLegitTotem] " + message);
    }

    @Override
    public String getInfoString() {
        return step == Step.IDLE ? "" : step.name().toLowerCase();
    }
}
