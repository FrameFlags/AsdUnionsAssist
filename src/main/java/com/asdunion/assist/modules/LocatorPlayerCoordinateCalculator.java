package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Either;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads the 1.21 locator bar waypoints, saves every visited coordinate to disk,
 * and exposes them through the private /locate command.
 */
public class LocatorPlayerCoordinateCalculator extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> trackSelf = sgGeneral.add(new BoolSetting.Builder()
        .name("track-self").description("Record your own positions too.")
        .defaultValue(true).build()
    );

    private final Setting<Integer> recordInterval = sgGeneral.add(new IntSetting.Builder()
        .name("record-interval").description("Ticks between position samples.")
        .defaultValue(20).min(1).max(200).sliderRange(1, 200).build()
    );

    private final Setting<Double> minDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("min-distance").description("Only record a new spot once the player moved this many blocks.")
        .defaultValue(8).min(0).max(200).sliderRange(0, 100).build()
    );

    private final Setting<Integer> maxPerPlayer = sgGeneral.add(new IntSetting.Builder()
        .name("max-per-player").description("Maximum saved spots per player. Oldest spots are dropped first.")
        .defaultValue(500).min(10).max(5000).sliderRange(10, 2000).build()
    );

    public record Visit(String uuid, String player, String dimension, double x, double y, double z,
                        double heading, long time, int color, boolean self) {}

    private record Coordinates(double x, double y, double z, boolean exact) {}

    private record Observation(double x, double z, double bearing, long time) {}

    private final Map<String, List<Visit>> visits = new java.util.LinkedHashMap<>();
    private final Map<String, List<Observation>> observations = new java.util.LinkedHashMap<>();
    private final File store;

    private int tickCounter;
    private boolean dirty;

    public LocatorPlayerCoordinateCalculator() {
        super(AsdUnionsAssist.CATEGORY, "locator-player-coordinate-calculator",
            "Records player coordinates from the locator bar and exposes them with /locate.");
        store = new File(mc.runDirectory, "asdunions-assist/player-locations.json");
        load();
    }

    public static LocatorPlayerCoordinateCalculator get() {
        return Modules.get().get(LocatorPlayerCoordinateCalculator.class);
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

        for (Map.Entry<String, List<Visit>> saved : visits.entrySet()) {
            if (!saved.getKey().startsWith("p-") || saved.getValue().isEmpty()) continue;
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

            String key = "p-" + id.get();
            String name = resolveName(id.get());

            Coordinates coords = coordinates(waypoint, id.get());
            if (coords != null) {
                List<Visit> list = visits.get(key);
                double heading = list == null || list.isEmpty() ? Double.NaN
                    : headingTowards(list.get(list.size() - 1), coords.x(), coords.z());

                record(name, key, dimension, coords.x(), coords.y(), coords.z(), heading, false);
                return;
            }

            // Direction-only waypoint: remember where we stood and which way
            // the bar pointed, then triangulate once we have moved.
            Object azimuth = readField(waypoint, "azimuth");
            if (!(azimuth instanceof Float bearing)) return;

            List<Observation> seen = observations.computeIfAbsent(key, k -> new ArrayList<>());
            seen.add(new Observation(mc.player.getX(), mc.player.getZ(), bearing, System.currentTimeMillis()));
            while (seen.size() > 24) seen.remove(0);

            double[] point = triangulate(seen);
            if (point != null) {
                record(name, key, dimension, point[0], mc.player.getY(), point[1], Double.NaN, false);
            }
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

        int colour = self ? 0xFF00FF00 : ((name.hashCode() & 0x00FFFFFF) | 0xFF000000);
        list.add(new Visit(key, name, dimension, x, y, z, heading, System.currentTimeMillis(), colour, self));
        while (list.size() > maxPerPlayer.get()) list.remove(0);
        dirty = true;
    }

    private static double headingTowards(Visit from, double x, double z) {
        double dx = x - from.x(), dz = z - from.z();
        if (dx * dx + dz * dz < 1.0E-4) return Double.NaN;
        return Math.toDegrees(Math.atan2(-dx, dz));
    }

    /**
     * Intersects two bearings taken from different positions. Vanilla stores
     * azimuth in radians as an absolute compass bearing, so the ray pointing
     * at the player is (-sin(bearing), cos(bearing)).
     */
    private static double[] triangulate(List<Observation> seen) {
        if (seen.size() < 2) return null;
        Observation a = seen.get(seen.size() - 1);

        for (int i = seen.size() - 2; i >= 0; i--) {
            Observation b = seen.get(i);
            double ox = a.x() - b.x(), oz = a.z() - b.z();
            if (ox * ox + oz * oz < 100) continue; // need >= 10 blocks of movement

            double d1x = -Math.sin(a.bearing()), d1z = Math.cos(a.bearing());
            double d2x = -Math.sin(b.bearing()), d2z = Math.cos(b.bearing());
            double denominator = d1x * d2z - d1z * d2x;
            if (Math.abs(denominator) < 1.0E-4) continue;

            double cross = (b.x() - a.x()) * d2z - (b.z() - a.z()) * d2x;
            double t = cross / denominator;
            if (t <= 0 || !Double.isFinite(t)) continue;

            double x = a.x() + t * d1x;
            double z = a.z() + t * d1z;
            if (!Double.isFinite(x) || !Double.isFinite(z)) continue;
            if (Math.abs(x) > 3.0E7 || Math.abs(z) > 3.0E7) continue;
            return new double[] { x, z };
        }
        return null;
    }

    // ── /locate API ───────────────────────────────────────────────────────────

    /** Latest saved (or live) coordinate for a name. */
    public Visit find(String query) {
        if (query == null || query.isBlank()) return null;
        String q = query.toLowerCase();

        Visit best = null;
        for (List<Visit> list : visits.values()) {
            for (Visit v : list) {
                String name = v.player().toLowerCase();
                if (!name.equals(q) && !name.contains(q)) continue;
                if (best == null || v.time() > best.time()) best = v;
            }
        }

        if (best != null) return best;

        // Fall back to a waypoint that is currently in range.
        if (mc.player == null || mc.getNetworkHandler() == null) return null;
        ClientWaypointHandler handler = mc.getNetworkHandler().getWaypointHandler();
        final Visit[] live = { null };
        handler.forEachWaypoint(mc.player, waypoint -> {
            Either<UUID, String> source = waypoint.getSource();
            Optional<UUID> id = source.left();
            if (id.isEmpty()) return;
            String name = resolveName(id.get());
            if (!name.toLowerCase().equals(q) && !name.toLowerCase().contains(q)) return;
            Coordinates coords = coordinates(waypoint, id.get());
            if (coords == null) return;
            live[0] = new Visit("p-" + id.get(), name,
                mc.world == null ? "?" : mc.world.getRegistryKey().getValue().getPath(),
                coords.x(), coords.y(), coords.z(), Double.NaN, System.currentTimeMillis(), 0, false);
        });
        return live[0];
    }

    /** One formatted line per player, using their most recent saved position. */
    public List<String> listPlayers() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<Visit>> entry : visits.entrySet()) {
            List<Visit> list = entry.getValue();
            if (list.isEmpty()) continue;
            Visit v = list.get(list.size() - 1);
            out.add(format(v));
        }
        return out;
    }

    public static String format(Visit v) {
        String here = String.format("%.0f, %.0f, %.0f", v.x(), v.y(), v.z());
        String nether = String.format("%.0f, %.0f, %.0f", v.x() / 8, v.y(), v.z() / 8);
        String time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(v.time()));
        return String.format("%s: %s [%s] | Nether: %s | %s", v.player(), here, v.dimension(), nether, time);
    }

    // ── Waypoint helpers ──────────────────────────────────────────────────────

    /** Exact block-centre coordinates, matching the vanilla locator bar. */
    private Coordinates coordinates(TrackedWaypoint waypoint, UUID uuid) {
        if (mc.player == null || mc.world == null) return null;

        Object blockPos = readField(waypoint, "pos");
        if (blockPos instanceof Vec3i pos) {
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

        // Azimuth waypoints carry no distance, so they cannot be coordinates.
        return null;
    }

    private String resolveName(UUID uuid) {
        ClientPlayNetworkHandler network = mc.getNetworkHandler();
        if (network != null) {
            var listEntry = network.getPlayerListEntry(uuid);
            if (listEntry != null) {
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
        return "unknown";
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
