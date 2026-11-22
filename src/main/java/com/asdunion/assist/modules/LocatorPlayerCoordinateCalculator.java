package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Either;
import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.world.ClientWaypointHandler;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.waypoint.TrackedWaypoint;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads the locator bar waypoint data, records every player position to disk,
 * and plots the history on a map with hover tooltips and click-to-copy.
 */
public class LocatorPlayerCoordinateCalculator extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTracker = settings.createGroup("Tracker");

    private final Setting<Boolean> showOnHud = sgGeneral.add(new BoolSetting.Builder()
        .name("show-on-hud").description("Draw currently tracked player coordinates on screen.")
        .defaultValue(true).build()
    );

    private final Setting<Integer> maxEntries = sgGeneral.add(new IntSetting.Builder()
        .name("max-entries").description("Maximum current players to list.")
        .defaultValue(12).min(1).max(40).sliderRange(1, 40)
        .visible(showOnHud::get).build()
    );

    private final Setting<Boolean> sortByDistance = sgGeneral.add(new BoolSetting.Builder()
        .name("sort-by-distance").description("List the closest players first.")
        .defaultValue(true).build()
    );

    private final Setting<Boolean> showMap = sgTracker.add(new BoolSetting.Builder()
        .name("show-map").description("Draw the saved location map.")
        .defaultValue(true).build()
    );

    private final Setting<Integer> mapSize = sgTracker.add(new IntSetting.Builder()
        .name("map-size").description("Map size in pixels.")
        .defaultValue(300).min(160).max(700).sliderRange(160, 700)
        .visible(showMap::get).build()
    );

    private final Setting<Boolean> trackSelf = sgTracker.add(new BoolSetting.Builder()
        .name("track-self").description("Record your own positions too.")
        .defaultValue(true).build()
    );

    private final Setting<Integer> recordInterval = sgTracker.add(new IntSetting.Builder()
        .name("record-interval").description("Ticks between position samples.")
        .defaultValue(20).min(1).max(200).sliderRange(1, 200).build()
    );

    private final Setting<Double> minDistance = sgTracker.add(new DoubleSetting.Builder()
        .name("min-distance").description("Only record a new spot once the player moved this many blocks.")
        .defaultValue(8).min(0).max(200).sliderRange(0, 100).build()
    );

    private final Setting<Integer> maxPerPlayer = sgTracker.add(new IntSetting.Builder()
        .name("max-per-player").description("Maximum saved spots per player. Oldest spots are dropped first.")
        .defaultValue(500).min(10).max(5000).sliderRange(10, 2000).build()
    );

    private record Visit(String uuid, String player, String dimension, double x, double y, double z, long time, int color) {}
    private record Entry(String name, double x, double y, double z, double distance, boolean exact) {}
    private record Dot(int x, int y, Visit visit) {}

    private final Map<String, List<Visit>> visits = new LinkedHashMap<>();
    private final List<Dot> dots = new ArrayList<>();
    private final File store;

    private int tickCounter;
    private boolean dirty;

    public LocatorPlayerCoordinateCalculator() {
        super(AsdUnionsAssist.CATEGORY, "locator-player-coordinate-calculator",
            "Tracks every player's visited coordinates from the locator bar and plots them on a map.");
        store = new File(mc.runDirectory, "asdunions-assist/player-locations.json");
        load();
    }

    @Override
    public void onDeactivate() {
        if (dirty) save();
    }

    // ── Recording ─────────────────────────────────────────────────────────────

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return;
        if (tickCounter++ % recordInterval.get() != 0) return;

        String dimension = mc.world.getRegistryKey().getValue().getPath();

        if (trackSelf.get()) {
            record(mc.player.getName().getString(), "self-" + dimension, dimension,
                mc.player.getX(), mc.player.getY(), mc.player.getZ());
        }

        ClientWaypointHandler handler = mc.getNetworkHandler().getWaypointHandler();
        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return;

            Coordinates coords = coordinates(waypoint);
            if (coords == null) return;

            String key = id.get().toString();
            String name = resolveName(id.get());
            record(name, key, dimension, coords.x(), coords.y(), coords.z());
        });

        if (dirty && tickCounter % 100 == 0) save();
    }

    private void record(String name, String key, String dimension, double x, double y, double z) {
        List<Visit> list = visits.computeIfAbsent(key, k -> new ArrayList<>());

        if (!list.isEmpty()) {
            Visit last = list.get(list.size() - 1);
            double dx = last.x() - x, dz = last.z() - z;
            if (last.dimension().equals(dimension) && Math.sqrt(dx * dx + dz * dz) < minDistance.get()) return;
        }

        int colour = (name.hashCode() & 0x00FFFFFF) | 0xFF000000;
        list.add(new Visit(key, name, dimension, x, y, z, System.currentTimeMillis(), colour));

        while (list.size() > maxPerPlayer.get()) list.remove(0);
        dirty = true;
    }

    // ── Current-position HUD ──────────────────────────────────────────────────

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (showOnHud.get() && mc.player != null && mc.world != null && mc.getNetworkHandler() != null) {
            List<Entry> entries = calculate();
            if (entries.isEmpty()) {
                event.drawContext.drawTextWithShadow(mc.textRenderer,
                    Text.literal("No players in locator range"), 4, 4, 0xAAAAAA);
            }
            int y = 4;
            for (Entry entry : entries) {
                String line = String.format("%s%s  %.0f, %.0f, %.0f  [%.0fm]",
                    entry.exact() ? "" : "~", entry.name(), entry.x(), entry.y(), entry.z(), entry.distance());
                event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line), 4, y, 0xFFFFFF);
                y += 10;
            }
        }
        if (showMap.get()) drawMap(event);
    }

    private List<Entry> calculate() {
        List<Entry> out = new ArrayList<>();
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return out;

        ClientWaypointHandler handler = mc.getNetworkHandler().getWaypointHandler();
        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return;
            Coordinates coords = coordinates(waypoint);
            if (coords == null) return;
            double distance = Math.sqrt(waypoint.squaredDistanceTo(mc.player));
            out.add(new Entry(resolveName(id.get()), coords.x(), coords.y(), coords.z(), distance, coords.exact()));
        });

        if (sortByDistance.get()) out.sort(Comparator.comparingDouble(Entry::distance));
        if (out.size() > maxEntries.get()) return new ArrayList<>(out.subList(0, maxEntries.get()));
        return out;
    }

    // ── Tracker map ───────────────────────────────────────────────────────────

    private void drawMap(Render2DEvent event) {
        dots.clear();
        if (mc.player == null) return;

        int size = mapSize.get();
        int x0 = event.screenWidth - size - 8;
        int y0 = 8;
        if (x0 < 4) return;

        event.drawContext.fill(x0, y0, x0 + size, y0 + size, 0x90000000);
        event.drawContext.fill(x0, y0, x0 + size, y0 + 1, 0xFFAAAAAA);
        event.drawContext.fill(x0, y0 + size - 1, x0 + size, y0 + size, 0xFFAAAAAA);
        event.drawContext.fill(x0, y0, x0 + 1, y0 + size, 0xFFAAAAAA);
        event.drawContext.fill(x0 + size - 1, y0, x0 + size, y0 + size, 0xFFAAAAAA);
        event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal("Player locations"), x0 + 4, y0 + 4, 0xFFFFFF);

        // Player marker at centre; derive scale from the farthest saved spot.
        double px = mc.player.getX(), pz = mc.player.getZ();
        double extent = 200;
        for (List<Visit> list : visits.values()) {
            for (Visit v : list) {
                extent = Math.max(extent, Math.max(Math.abs(v.x() - px), Math.abs(v.z() - pz)));
            }
        }
        double scale = (size - 24) / (2 * extent);
        int cx = x0 + size / 2, cy = y0 + size / 2;

        event.drawContext.fill(cx - 2, cy - 2, cx + 3, cy + 3, 0xFFFFFFFF);

        double mouseX = mc.mouse.getX();
        double mouseY = mc.mouse.getY();
        Visit hovered = null;

        for (List<Visit> list : visits.values()) {
            for (Visit v : list) {
                int dx = cx + (int) ((v.x() - px) * scale);
                int dy = cy + (int) ((v.z() - pz) * scale);
                if (dx < x0 + 2 || dx > x0 + size - 2 || dy < y0 + 2 || dy > y0 + size - 2) continue;

                event.drawContext.fill(dx - 2, dy - 2, dx + 3, dy + 3, v.color());
                dots.add(new Dot(dx, dy, v));

                if (Math.abs(mouseX - dx) <= 6 && Math.abs(mouseY - dy) <= 6) hovered = v;
            }
        }

        if (hovered != null) {
            String line1 = hovered.player() + "  " + hovered.dimension();
            String line2 = String.format("%.0f, %.0f, %.0f", hovered.x(), hovered.y(), hovered.z());
            String time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(hovered.time()));
            String line3 = time + "  (click to copy)";

            int tw = Math.max(mc.textRenderer.getWidth(line1),
                Math.max(mc.textRenderer.getWidth(line2), mc.textRenderer.getWidth(line3))) + 8;
            int tx = (int) Math.min(mouseX + 10, event.screenWidth - tw - 2);
            int ty = (int) Math.max(mouseY - 34, 2);
            event.drawContext.fill((int) tx, (int) ty, (int) tx + tw, (int) ty + 34, 0xFF202020);
            event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line1), (int) tx + 4, (int) ty + 2, 0xFFFFFF);
            event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line2), (int) tx + 4, (int) ty + 12, 0xFFFFFF);
            event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line3), (int) tx + 4, (int) ty + 22, 0xAAAAAA);
        }
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (!showMap.get() || event.action != KeyAction.Press || event.button() != 0) return;
        if (mc.player == null) return;

        double mouseX = mc.mouse.getX(), mouseY = mc.mouse.getY();
        for (Dot dot : dots) {
            if (Math.abs(mouseX - dot.x()) > 6 || Math.abs(mouseY - dot.y()) > 6) continue;

            Visit v = dot.visit();
            String overworld = String.format("%.0f, %.0f, %.0f", v.x() * 8, v.y(), v.z() * 8);
            String nether = String.format("%.0f, %.0f, %.0f", v.x() / 8, v.y(), v.z() / 8);
            String here = String.format("%.0f, %.0f, %.0f", v.x(), v.y(), v.z());

            mc.keyboard.setClipboard(v.player() + " @ " + here + " [" + v.dimension()
                + "] | Overworld: " + overworld + " | Nether: " + nether);
            info("Copied coordinates for " + v.player() + " to clipboard.");
            event.cancel();
            return;
        }
    }

    // ── Waypoint helpers ──────────────────────────────────────────────────────

    private record Coordinates(double x, double y, double z, boolean exact) {}

    private Coordinates coordinates(TrackedWaypoint waypoint) {
        Object blockPos = readField(waypoint, "pos");
        Object chunkPos = readField(waypoint, "chunkPos");
        if (mc.player == null) return null;

        if (blockPos instanceof Vec3i pos) {
            return new Coordinates(pos.getX(), pos.getY(), pos.getZ(), true);
        }
        if (chunkPos instanceof ChunkPos chunk) {
            return new Coordinates((double) chunk.x * 16, mc.player.getY(), (double) chunk.z * 16, false);
        }
        return null;
    }

    private String resolveName(UUID uuid) {
        var listEntry = mc.getNetworkHandler().getPlayerListEntry(uuid);
        if (listEntry != null && listEntry.getDisplayName() != null) return listEntry.getDisplayName().getString();
        var player = mc.world.getPlayerByUuid(uuid);
        if (player != null) return player.getName().getString();
        return uuid.toString().substring(0, 8);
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

    // ── Persistence ───────────────────────────────────────────────────────────

    private void save() {
        try {
            JsonArray array = new JsonArray();
            for (List<Visit> list : visits.values()) {
                for (Visit v : list) {
                    JsonObject o = new JsonObject();
                    o.addProperty("uuid", v.uuid());
                    o.addProperty("player", v.player());
                    o.addProperty("dimension", v.dimension());
                    o.addProperty("x", v.x());
                    o.addProperty("y", v.y());
                    o.addProperty("z", v.z());
                    o.addProperty("time", v.time());
                    o.addProperty("color", v.color());
                    array.add(o);
                }
            }

            JsonObject root = new JsonObject();
            root.add("visits", array);

            Files.createDirectories(store.getParentFile().toPath());
            Files.writeString(store.toPath(), root.toString());
            dirty = false;
        } catch (Exception ignored) {
            // A failed save must never break the game loop.
        }
    }

    private void load() {
        try {
            if (!store.exists()) return;
            JsonObject root = JsonParser.parseString(Files.readString(store.toPath())).getAsJsonObject();
            JsonArray array = root.getAsJsonArray("visits");
            if (array == null) return;

            for (int i = 0; i < array.size(); i++) {
                JsonObject o = array.get(i).getAsJsonObject();
                Visit v = new Visit(
                    o.get("uuid").getAsString(),
                    o.get("player").getAsString(),
                    o.get("dimension").getAsString(),
                    o.get("x").getAsDouble(),
                    o.get("y").getAsDouble(),
                    o.get("z").getAsDouble(),
                    o.get("time").getAsLong(),
                    o.get("color").getAsInt()
                );
                visits.computeIfAbsent(v.uuid(), k -> new ArrayList<>()).add(v);
            }
        } catch (Exception ignored) {
            // Corrupt file: start fresh rather than crashing.
        }
    }
}
