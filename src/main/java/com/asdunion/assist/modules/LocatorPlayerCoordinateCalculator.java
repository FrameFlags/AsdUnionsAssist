package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import com.mojang.datafixers.util.Either;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.world.ClientWaypointHandler;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.waypoint.TrackedWaypoint;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads the same ClientWaypointHandler data the 1.21 locator bar renders and
 * turns every tracked player waypoint into an actual coordinate.
 */
public class LocatorPlayerCoordinateCalculator extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> showOnHud = sgGeneral.add(new BoolSetting.Builder()
        .name("show-on-hud")
        .description("Draw the calculated player coordinates on screen.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> maxEntries = sgGeneral.add(new IntSetting.Builder()
        .name("max-entries")
        .description("Maximum number of players to list.")
        .defaultValue(12)
        .min(1)
        .max(40)
        .sliderRange(1, 40)
        .visible(showOnHud::get)
        .build()
    );

    private final Setting<Boolean> sortByDistance = sgGeneral.add(new BoolSetting.Builder()
        .name("sort-by-distance")
        .description("List the closest players first.")
        .defaultValue(true)
        .build()
    );

    private record Entry(String name, double x, double y, double z, double distance, boolean exact) {}

    public LocatorPlayerCoordinateCalculator() {
        super(AsdUnionsAssist.CATEGORY, "locator-player-coordinate-calculator",
            "Calculates every player's coordinates from the locator bar waypoint data.");
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (!showOnHud.get() || mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return;

        List<Entry> entries = calculate();
        if (entries.isEmpty()) return;

        int y = 4;
        for (Entry entry : entries) {
            String marker = entry.exact() ? "" : "~";
            String line = String.format("%s%s  %.0f, %.0f, %.0f  [%.0fm]",
                marker, entry.name(), entry.x(), entry.y(), entry.z(), entry.distance());
            event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line), 4, y, 0xFFFFFF);
            y += 10;
        }
    }

    /** All player waypoints the locator bar currently receives, as coordinates. */
    public List<Entry> calculate() {
        List<Entry> out = new ArrayList<>();
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return out;

        ClientPlayNetworkHandler network = mc.getNetworkHandler();
        ClientWaypointHandler handler = network.getWaypointHandler();

        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return; // non-player locator marker

            String name = resolveName(id.get());
            if (name == null) return;

            double x, y, z;
            boolean exact;

            // The concrete Positional/ChunkBased types are private inner
            // classes, so read their data fields directly from the instance.
            Object blockPos = readField(waypoint, "pos");
            Object chunkPos = readField(waypoint, "chunkPos");

            if (blockPos instanceof Vec3i pos) {
                x = pos.getX();
                y = pos.getY();
                z = pos.getZ();
                exact = true;
            } else if (chunkPos instanceof ChunkPos chunk) {
                x = (double) chunk.x * 16;
                z = (double) chunk.z * 16;
                y = mc.player.getY();
                exact = false;
            } else {
                return; // azimuth-only waypoints have no coordinates
            }

            double distance = Math.sqrt(waypoint.squaredDistanceTo(mc.player));
            out.add(new Entry(name, x, y, z, distance, exact));
        });

        if (sortByDistance.get()) out.sort(Comparator.comparingDouble(Entry::distance));
        if (out.size() > maxEntries.get()) return new ArrayList<>(out.subList(0, maxEntries.get()));
        return out;
    }

    private static Object readField(Object object, String name) {
        Class<?> type = object.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }
        return null;
    }

    private String resolveName(UUID uuid) {
        var listEntry = mc.getNetworkHandler().getPlayerListEntry(uuid);
        if (listEntry != null) {
            Text display = listEntry.getDisplayName();
            if (display != null) return display.getString();
        }

        var player = mc.world.getPlayerByUuid(uuid);
        if (player != null) return player.getName().getString();

        // Waypoints can be sent for players without a tab-list entry; those are
        // still players, so show a shortened UUID rather than dropping them.
        return uuid.toString().substring(0, 8);
    }
}
