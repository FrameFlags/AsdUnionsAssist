package com.asdunion.assist.utils;

import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Measures how much of an entity's hitbox is exposed outside cobweb blocks. */
public final class WebHitbox {
    /** 7³ = 343 samples, fine enough for a 3% exposure threshold. */
    private static final int RESOLUTION = 7;
    private static final Map<Integer, CachedExposure> CACHE = new HashMap<>();

    private WebHitbox() {}

    private record CachedExposure(long tick, float percent) {}

    private static List<Vec3d> samples(Entity entity) {
        Box box = entity.getBoundingBox();
        double inset = 0.02;
        double minX = box.minX + inset, maxX = box.maxX - inset;
        double minY = box.minY + inset, maxY = box.maxY - inset;
        double minZ = box.minZ + inset, maxZ = box.maxZ - inset;
        List<Vec3d> points = new ArrayList<>(RESOLUTION * RESOLUTION * RESOLUTION);
        for (int ix = 0; ix < RESOLUTION; ix++) {
            double x = minX + (maxX - minX) * ix / (double) (RESOLUTION - 1);
            for (int iy = 0; iy < RESOLUTION; iy++) {
                double y = minY + (maxY - minY) * iy / (double) (RESOLUTION - 1);
                for (int iz = 0; iz < RESOLUTION; iz++) {
                    double z = minZ + (maxZ - minZ) * iz / (double) (RESOLUTION - 1);
                    points.add(new Vec3d(x, y, z));
                }
            }
        }
        return points;
    }

    private static boolean isWeb(World world, Vec3d point) {
        return world.getBlockState(BlockPos.ofFloored(point)).isOf(Blocks.COBWEB);
    }

    /** Percentage of the hitbox volume that is NOT inside a cobweb block. */
    public static float exposurePercent(World world, Entity entity) {
        long tick = world.getTime();
        CachedExposure cached = CACHE.get(entity.getId());
        if (cached != null && cached.tick == tick) return cached.percent;

        List<Vec3d> points = samples(entity);
        int exposed = 0;
        for (Vec3d point : points) {
            if (!isWeb(world, point)) exposed++;
        }
        float percent = (float) exposed * 100f / points.size();
        CACHE.put(entity.getId(), new CachedExposure(tick, percent));
        return percent;
    }

    public static boolean isWebbed(World world, Entity entity) {
        return exposurePercent(world, entity) < 100f;
    }

    public static boolean isFullyWebbed(World world, Entity entity) {
        return exposurePercent(world, entity) <= 0f;
    }

    /**
     * A point inside the exposed part of the hitbox that a web-free ray can
     * reach from the eye. Chooses the reachable sample closest to the center
     * of the exposed patch so the attack lands on the exposed hitbox, not on
     * the cobweb-hidden middle.
     */
    public static Vec3d exposedAimPoint(World world, Entity entity, Vec3d eye) {
        List<Vec3d> points = samples(entity);
        Vec3d sum = new Vec3d(0, 0, 0);
        int count = 0;
        for (Vec3d point : points) {
            if (isWeb(world, point)) continue;
            sum = sum.add(point);
            count++;
        }
        if (count == 0) return null;

        Vec3d center = sum.multiply(1.0 / count);
        Vec3d best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (Vec3d point : points) {
            if (isWeb(world, point)) continue;
            if (!hasClearRay(world, eye, point)) continue;
            double distance = point.distanceTo(center);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = point;
            }
        }
        return best;
    }

    private static boolean hasClearRay(World world, Vec3d from, Vec3d to) {
        double distance = from.distanceTo(to);
        int steps = Math.max(2, (int) Math.ceil(distance / 0.05));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            Vec3d point = from.lerp(to, t);
            if (to.distanceTo(point) > 0.08 && isWeb(world, point)) return false;
        }
        return true;
    }
}
