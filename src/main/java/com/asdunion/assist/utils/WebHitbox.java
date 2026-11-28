package com.asdunion.assist.utils;

import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/** Detects whether an entity hitbox is fully inside cobweb blocks. */
public final class WebHitbox {
    private WebHitbox() {}

    /** Samples covering the corners, face centers and center of the hitbox. */
    private static List<Vec3d> samples(Entity entity) {
        Box box = entity.getBoundingBox();
        double inset = 0.05;
        double[] xs = {box.minX + inset, (box.minX + box.maxX) / 2.0, box.maxX - inset};
        double[] ys = {box.minY + inset, (box.minY + box.maxY) / 2.0, box.maxY - inset};
        double[] zs = {box.minZ + inset, (box.minZ + box.maxZ) / 2.0, box.maxZ - inset};
        List<Vec3d> points = new ArrayList<>(27);
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) points.add(new Vec3d(x, y, z));
            }
        }
        return points;
    }

    private static boolean isWeb(World world, Vec3d point) {
        return world.getBlockState(BlockPos.ofFloored(point)).isOf(Blocks.COBWEB);
    }

    /** True when at least one sampled point touches a cobweb block. */
    public static boolean isWebbed(World world, Entity entity) {
        for (Vec3d point : samples(entity)) {
            if (isWeb(world, point)) return true;
        }
        return false;
    }

    /** True only when every sampled point is inside a cobweb block. */
    public static boolean isFullyWebbed(World world, Entity entity) {
        for (Vec3d point : samples(entity)) {
            if (!isWeb(world, point)) return false;
        }
        return true;
    }

    /**
     * Lowest exposed point that a clear (web-free) ray can reach from the eye.
     * Returns null when the entity is fully enclosed or the exposed part is
     * still behind cobweb from the attacker's position.
     */
    public static Vec3d exposedAimPoint(World world, Entity entity, Vec3d eye) {
        if (!isWebbed(world, entity)) return null;
        Vec3d best = null;
        double bestY = Double.POSITIVE_INFINITY;
        for (Vec3d point : samples(entity)) {
            if (isWeb(world, point)) continue;
            if (!hasClearRay(world, eye, point)) continue;
            if (point.y < bestY) {
                bestY = point.y;
                best = point;
            }
        }
        return best;
    }

    /** True when the hit is currently legal under the cobweb rule. */
    public static boolean canHit(World world, Entity entity, Vec3d eye) {
        if (!isWebbed(world, entity)) return true;
        return exposedAimPoint(world, entity, eye) != null;
    }

    private static boolean hasClearRay(World world, Vec3d from, Vec3d to) {
        double distance = from.distanceTo(to);
        int steps = Math.max(2, (int) Math.ceil(distance / 0.1));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            Vec3d point = from.lerp(to, t);
            double remaining = to.distanceTo(point);
            if (remaining > 0.12 && isWeb(world, point)) return false;
        }
        return true;
    }
}
