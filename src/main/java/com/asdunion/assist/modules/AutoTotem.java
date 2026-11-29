package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;

/**
 * PrimeBot-style auto totem: a universal pre-arm pass using only vanilla
 * inventory interactions. No packet-only clicks, no pop triggers, no health
 * thresholds and no cooldown. Vanilla death protection only scans the hands,
 * so the totem is physically moved into the offhand.
 */
public class AutoTotem extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
        .name("debug")
        .description("Log totem pre-arm decisions.")
        .defaultValue(false)
        .build()
    );

    private int pendingTicks;
    private int pendingSlot = -1;

    public AutoTotem() {
        super(AsdUnionsAssist.CATEGORY, "auto-totem",
            "PrimeBot-style legit totem pre-arm: keep death protection in the offhand via normal inventory moves.");
    }

    @Override
    public void onActivate() {
        Module legacy = Modules.get().get(AutoLegitTotem.class);
        if (legacy != null && legacy.isActive()) {
            legacy.toggle();
            warning("Disabled AutoLegitTotem; this module now owns the offhand.");
        }
        pendingTicks = 0;
        pendingSlot = -1;
    }

    @Override
    public void onDeactivate() {
        pendingTicks = 0;
        pendingSlot = -1;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || !mc.player.isAlive()) return;
        if (mc.currentScreen != null) return;

        ItemStack offhand = mc.player.getOffHandStack();

        // Rule 1: already armed. Vanilla scans the hands for death protection.
        if (isDeathProtection(offhand)) {
            pendingTicks = 0;
            pendingSlot = -1;
            return;
        }

        // Rule 2: never trade an offhand shield for a totem.
        if (offhand.getItem() == Items.SHIELD) {
            pendingTicks = 0;
            pendingSlot = -1;
            return;
        }

        if (pendingTicks > 0) {
            pendingTicks--;
            return;
        }

        // Rule 3: swap any carried totem into the offhand. The displaced item
        // lands in the totem's old slot, exactly like a player's inventory click.
        int slot = findTotemSlot();
        if (slot == -1) return;

        InvUtils.move().from(slot).toOffhand();
        pendingSlot = slot;
        pendingTicks = 5;
        if (debug.get()) info("pre-armed totem from slot " + slot);
    }

    private static boolean isDeathProtection(ItemStack stack) {
        return !stack.isEmpty() && stack.get(DataComponentTypes.DEATH_PROTECTION) != null;
    }

    private int findTotemSlot() {
        var inventory = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inventory.getStack(i);
            if (isDeathProtection(stack)) return i;
        }
        return -1;
    }
}
