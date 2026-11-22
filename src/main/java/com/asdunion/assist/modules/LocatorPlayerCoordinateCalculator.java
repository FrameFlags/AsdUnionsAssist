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

/** Locator-bar based persistent coordinate tracker with a live map. */
public class LocatorPlayerCoordinateCalculator extends Module {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0xFFAAAAAA;
    private static final int GREEN = 0xFF00FF00;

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
        .defaultValue(320).min(160).max(700).sliderRange(160, 700)
        .visible(showMap::get).build()
    );

    private final Setting<Boolean> showAllDimensions = sgTracker.add(new BoolSetting.Builder()
        .name("show-all-dimensions").description("Plot saved spots from every dimension. Off: only the dimension you are in.")
        .defaultValue(false).build()
    );

    private final Setting<Boolean> trackSelf = sgTracker.add(new BoolSetting.Builder()
        .name("track-self").description("Record your own positions too (green dot).")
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

    private record Visit(String uuid, String player, String dimension, double x, double y, double z,
                         double heading, long time, int color, boolean self) {}

    private record Entry(String name, double x, double y, double z, double distance, boolean exact) {}

    private record Point(double x, double y, double z, double heading, int color, Visit visit, boolean live) {}

    private record Dot(int x, int y, Point point) {}

    private record Coordinates(double x, double y, double z, boolean exact) {}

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

        // Correct names on records saved before the tab list was available.
        for (Map.Entry<String, List<Visit>> saved : visits.entrySet()) {
            if (!saved.getKey().startsWith("p-")) continue;
            try {
                UUID uuid = UUID.fromString(saved.getKey().substring(2));
                String realName = resolveName(uuid);
                if (realName == null || realName.equals(saved.getValue().get(0).player())) continue;
                for (int i = 0; i < saved.getValue().size(); i++) {
                    Visit v = saved.getValue().get(i);
                    saved.getValue().set(i, new Visit(v.uuid(), realName, v.dimension(), v.x(), v.y(),
                        v.z(), v.heading(), v.time(), v.color(), v.self()));
                }
                dirty = true;
            } catch (IllegalArgumentException ignored) {
                // Not a UUID-keyed player record.
            }
        }

        if (trackSelf.get()) {
            record("You", "self", dimension, mc.player.getX(), mc.player.getY(), mc.player.getZ(),
                mc.player.getYaw(), true);
        }

        ClientWaypointHandler handler = mc.getNetworkHandler().getWaypointHandler();
        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return;

            Coordinates coords = coordinates(waypoint, id.get());
            if (coords == null) return;

            String key = "p-" + id.get();
            String name = resolveName(id.get());
            List<Visit> list = visits.get(key);
            double heading = list == null || list.isEmpty() ? Double.NaN
                : headingTowards(list.get(list.size() - 1), coords.x(), coords.z());

            record(name, key, dimension, coords.x(), coords.y(), coords.z(), heading, false);
        });

        if (dirty) save();
    }

    private void record(String name, String key, String dimension, double x, double y, double z,
                        double heading, boolean self) {
        List<Visit> list = visits.computeIfAbsent(key, k -> new ArrayList<>());

        if (!list.isEmpty()) {
            Visit last = list.get(list.size() - 1);
            double dx = last.x() - x, dz = last.z() - z;
            if (last.dimension().equals(dimension) && Math.sqrt(dx * dx + dz * dz) < minDistance.get()) return;
        }

        int colour = self ? GREEN : ((name.hashCode() & 0x00FFFFFF) | 0xFF000000);
        list.add(new Visit(key, name, dimension, x, y, z, heading, System.currentTimeMillis(), colour, self));
        while (list.size() > maxPerPlayer.get()) list.remove(0);
        dirty = true;
    }

    private static double headingTowards(Visit from, double x, double z) {
        double dx = x - from.x(), dz = z - from.z();
        if (dx * dx + dz * dz < 1.0E-4) return Double.NaN;
        return Math.toDegrees(Math.atan2(-dx, dz));
    }

    // ── HUD ───────────────────────────────────────────────────────────────────

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (showOnHud.get() && mc.player != null && mc.world != null && mc.getNetworkHandler() != null) {
            List<Entry> entries = calculate();
            if (entries.isEmpty()) {
                event.drawContext.drawTextWithShadow(mc.textRenderer,
                    Text.literal("No players in locator range"), 4, 4, GREY);
            }
            int y = 4;
            for (Entry entry : entries) {
                String line = String.format("%s%s  %.0f, %.0f, %.0f  [%.0fm]",
                    entry.exact() ? "" : "~", entry.name(), entry.x(), entry.y(), entry.z(), entry.distance());
                event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line), 4, y, WHITE);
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
            Coordinates coords = coordinates(waypoint, id.get());
            if (coords == null) return;
            double distance = Math.sqrt(waypoint.squaredDistanceTo(mc.player));
            out.add(new Entry(resolveName(id.get()), coords.x(), coords.y(), coords.z(), distance, coords.exact()));
        });

        if (sortByDistance.get()) out.sort(Comparator.comparingDouble(Entry::distance));
        if (out.size() > maxEntries.get()) return new ArrayList<>(out.subList(0, maxEntries.get()));
        return out;
    }

    // ── Map ───────────────────────────────────────────────────────────────────

    private void drawMap(Render2DEvent event) {
        dots.clear();
        if (mc.player == null) return;

        List<Point> points = collectPoints();
        if (points.isEmpty()) return;

        int size = mapSize.get();
        int x0 = event.screenWidth - size - 8;
        int y0 = 8;
        if (x0 < 4) return;

        event.drawContext.fill(x0, y0, x0 + size, y0 + size, 0x90000000);
        event.drawContext.fill(x0, y0, x0 + size, y0 + 1, GREY);
        event.drawContext.fill(x0, y0 + size - 1, x0 + size, y0 + size, GREY);
        event.drawContext.fill(x0, y0, x0 + 1, y0 + size, GREY);
        event.drawContext.fill(x0 + size - 1, y0, x0 + size, y0 + size, GREY);
        event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal("Player locations"), x0 + 4, y0 + 3, WHITE);

        double minX = points.get(0).x(), maxX = minX, minZ = points.get(0).z(), maxZ = minZ;
        for (Point p : points) {
            minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
            minZ = Math.min(minZ, p.z()); maxZ = Math.max(maxZ, p.z());
        }
        double span = Math.max(80, Math.max(maxX - minX, maxZ - minZ) * 1.2);
        double scale = (size - 24) / span;
        double midX = (minX + maxX) / 2, midZ = (minZ + maxZ) / 2;
        int cx = x0 + size / 2, cy = y0 + size / 2;

        double mouseX = mc.mouse.getX(), mouseY = mc.mouse.getY();
        Point hovered = null;

        for (Point p : points) {
            int px = cx + (int) ((p.x() - midX) * scale);
            int py = cy + (int) ((p.z() - midZ) * scale);
            if (px < x0 + 2 || px > x0 + size - 2 || py < y0 + 2 || py > y0 + size - 2) continue;

            event.drawContext.fill(px - 2, py - 2, px + 3, py + 3, p.color());
            drawArrow(event, px, py, p.heading(), p.color());
            dots.add(new Dot(px, py, p));

            if (Math.abs(mouseX - px) <= 6 && Math.abs(mouseY - py) <= 6) hovered = p;
        }

        if (hovered != null) drawTooltip(event, hovered, mouseX, mouseY);
    }

    /** Saved spots plus live current positions of every player (and you). */
    private List<Point> collectPoints() {
        List<Point> out = new ArrayList<>();
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return out;

        out.add(new Point(mc.player.getX(), mc.player.getY(), mc.player.getZ(),
            mc.player.getYaw(), GREEN, null, true));

        String currentDimension = mc.world.getRegistryKey().getValue().getPath();
        for (List<Visit> list : visits.values()) {
            for (Visit v : list) {
                if (!showAllDimensions.get() && !v.dimension().equals(currentDimension)) continue;
                out.add(new Point(v.x(), v.y(), v.z(), v.heading(), v.color(), v, false));
            }
        }

        ClientWaypointHandler handler = mc.getNetworkHandler().getWaypointHandler();
        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return;
            Coordinates coords = coordinates(waypoint, id.get());
            if (coords == null) return;

            String key = "p-" + id.get();
            List<Visit> list = visits.get(key);
            double heading = list == null || list.isEmpty() ? Double.NaN
                : headingTowards(list.get(list.size() - 1), coords.x(), coords.z());

            int colour = ((resolveName(id.get()).hashCode() & 0x00FFFFFF) | 0xFF000000);
            out.add(new Point(coords.x(), coords.y(), coords.z(), heading, colour, null, true));
        });
        return out;
    }

    /** Short filled line showing which way someone is facing. */
    private static void drawArrow(Render2DEvent event, int x, int y, double yawDegrees, int color) {
        if (Double.isNaN(yawDegrees)) return;
        double rad = Math.toRadians(yawDegrees);
        double dx = -Math.sin(rad), dy = Math.cos(rad);
        for (int i = 3; i <= 9; i++) {
            int ax = x + (int) (dx * i), ay = y + (int) (dy * i);
            event.drawContext.fill(ax, ay, ax + 1, ay + 1, color);
        }
    }

    private void drawTooltip(Render2DEvent event, Point point, double mouseX, double mouseY) {
        String name = point.live() && point.visit() == null ? "Live position" :
            (point.visit() == null ? "Player" : point.visit().player());
        String dimension = point.visit() == null
            ? mc.world.getRegistryKey().getValue().getPath() : point.visit().dimension();
        String line1 = name + "  [" + dimension + "]";
        String line2 = String.format("%.0f, %.0f, %.0f", point.x(), point.y(), point.z());
        String time = point.visit() == null ? "live" :
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(point.visit().time()));
        String line3 = time + "   (click to copy)";

        int tw = Math.max(mc.textRenderer.getWidth(line1),
            Math.max(mc.textRenderer.getWidth(line2), mc.textRenderer.getWidth(line3))) + 8;
        int tx = (int) Math.min(mouseX + 10, event.screenWidth - tw - 2);
        int ty = (int) Math.max(mouseY - 34, 2);

        event.drawContext.fill(tx, ty, tx + tw, ty + 34, 0xFF202020);
        event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line1), tx + 4, ty + 2, WHITE);
        event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line2), tx + 4, ty + 12, WHITE);
        event.drawContext.drawTextWithShadow(mc.textRenderer, Text.literal(line3), tx + 4, ty + 22, GREY);
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (!showMap.get() || event.action != KeyAction.Press || event.button() != 0) return;
        if (mc.player == null) return;

        double mouseX = mc.mouse.getX(), mouseY = mc.mouse.getY();
        for (Dot dot : dots) {
            if (Math.abs(mouseX - dot.x()) > 6 || Math.abs(mouseY - dot.y()) > 6) continue;

            Point p = dot.point();
            String overworld = String.format("%.0f, %.0f, %.0f", p.x() * 8, p.y(), p.z() * 8);
            String nether = String.format("%.0f, %.0f, %.0f", p.x() / 8, p.y(), p.z() / 8);
            String here = String.format("%.0f, %.0f, %.0f", p.x(), p.y(), p.z());
            String name = p.visit() != null ? p.visit().player() : "Live position";

            mc.keyboard.setClipboard(name + " @ " + here + " | Overworld: " + overworld + " | Nether: " + nether);
            info("Copied coordinates for " + name + " to clipboard.");
            event.cancel();
            return;
        }
    }

    // ── Waypoint helpers ──────────────────────────────────────────────────────

    /** Exact block-centre coordinates, matching the vanilla locator bar. */
    private Coordinates coordinates(TrackedWaypoint waypoint, UUID uuid) {
        if (mc.player == null || mc.world == null) return null;

        Object blockPos = readField(waypoint, "pos");
        if (blockPos instanceof Vec3i pos) {
            // Vanilla uses the live entity position while it sits within 3
            // blocks of the transmitted block, otherwise the block centre.
            var entity = mc.world.getPlayerByUuid(uuid);
            if (entity != null && entity.getBlockPos().getManhattanDistance(pos) <= 3) {
                return new Coordinates(entity.getX(), entity.getY(), entity.getZ(), true);
            }
            return new Coordinates(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, true);
        }

        Object chunkPos = readField(waypoint, "chunkPos");
        if (chunkPos instanceof ChunkPos chunk) {
            var centre = chunk.getCenterAtY(mc.player.getBlockY());
            return new Coordinates(centre.getX() + 0.5, centre.getY() + 0.5, centre.getZ() + 0.5, false);
        }

        // Azimuth-only waypoints have infinite distance in vanilla, so they
        // carry no usable coordinate and must not be plotted as one.
        return null;
    }

    private String resolveName(UUID uuid) {
        ClientPlayNetworkHandler network = mc.getNetworkHandler();
        if (network != null) {
            var listEntry = network.getPlayerListEntry(uuid);
            if (listEntry != null) {
                // profile.name() is the real account name from the tab list.
                if (listEntry.getProfile() != null && listEntry.getProfile().name() != null) {
                    return listEntry.getProfile().name();
                }
                if (listEntry.getDisplayName() != null) return listEntry.getDisplayName().getString();
            }
        }
        if (mc.world != null) {
            var player = mc.world.getPlayerByUuid(uuid);
            if (player != null) return player.getName().getString();
        }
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
                    o.addProperty("heading", v.heading());
                    o.addProperty("time", v.time());
                    o.addProperty("color", v.color());
                    o.addProperty("self", v.self());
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
                    o.has("heading") ? o.get("heading").getAsDouble() : Double.NaN,
                    o.get("time").getAsLong(),
                    o.get("color").getAsInt(),
                    o.has("self") && o.get("self").getAsBoolean()
                );
                visits.computeIfAbsent(v.uuid(), k -> new ArrayList<>()).add(v);
            }
        } catch (Exception ignored) {
            // Corrupt file: start fresh rather than crashing.
        }
    }
}
