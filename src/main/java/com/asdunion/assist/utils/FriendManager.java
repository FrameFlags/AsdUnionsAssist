package com.asdunion.assist.utils;

import com.asdunion.assist.modules.AddFriend;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.meteor.KeyEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.systems.friends.Friend;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

/**
 * Global (module-independent) friend listener. Registered once on the Meteor
 * event bus from {@code AsdUnionsAssist.onInitialize()}, so the C key and the
 * blue friend ESP work whether or not the AddFriend module is enabled.
 */
public class FriendManager {
    public static final FriendManager INSTANCE = new FriendManager();

    private static final long TYPE_DELAY_MS = 500L;

    // FDPClient's friend ESP colours: 0.15/0.35/1/0.18, 0.15/0.35/1/1, and the
    // tracer Color(0, 0, 255, 150).
    private static final Color FILL = new Color(38, 89, 255, 46);
    private static final Color OUTLINE = new Color(38, 89, 255, 255);
    private static final Color TRACER = new Color(0, 0, 255, 150);

    private String pendingName = "";
    private long pendingSinceMs;

    private FriendManager() {}

    /** True when this entity is one of Meteor's friends. */
    public static boolean isFriend(Entity entity) {
        if (!(entity instanceof PlayerEntity player)) return false;
        Friends friends = Friends.get();
        return friends != null && friends.isFriend(player);
    }

    /** Inverse of {@link #isFriend(Entity)}; non-players are always attackable. */
    public static boolean shouldAttack(Entity entity) {
        if (!(entity instanceof PlayerEntity player)) return true;
        Friends friends = Friends.get();
        return friends == null || friends.shouldAttack(player);
    }

    /**
     * Called from the AddFriend text box on every keystroke. The name is only
     * committed once it has stopped changing for {@link #TYPE_DELAY_MS}.
     */
    public void queueName(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            pendingName = "";
            pendingSinceMs = 0;
            return;
        }
        if (!trimmed.equals(pendingName)) {
            pendingName = trimmed;
            pendingSinceMs = System.currentTimeMillis();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (pendingName.isEmpty() || pendingSinceMs == 0) return;
        if (System.currentTimeMillis() - pendingSinceMs < TYPE_DELAY_MS) return;

        String name = pendingName;
        pendingName = "";
        pendingSinceMs = 0;
        addName(name);
    }

    /** Add a name to Meteor's friends list and clear the text box. */
    public void addName(String name) {
        if (name == null || name.isBlank() || name.contains(" ")) {
            clearName();
            return;
        }
        Friends friends = Friends.get();
        if (friends == null) return;

        if (friends.get(name) != null) {
            feedback("§c" + name + " is already a friend.");
        } else if (friends.add(new Friend(name))) {
            feedback("§aAdded §f" + name + " §ato your friends.");
        } else {
            feedback("§cCould not add " + name + " as a friend.");
        }
        clearName();
    }

    /** Remove a name from Meteor's friends list. */
    public void removeName(String name) {
        if (name == null || name.isBlank()) return;
        Friends friends = Friends.get();
        if (friends == null) return;

        Friend friend = friends.get(name);
        if (friend != null && friends.remove(friend)) {
            feedback("§cRemoved §f" + name + " §cfrom your friends.");
        } else {
            feedback("§c" + name + " is not a friend.");
        }
    }

    /** Toggle the player under the crosshair (C press, handled in-world only). */
    @EventHandler
    private void onKey(KeyEvent event) {
        if (event.action != KeyAction.Press || event.key() != GLFW.GLFW_KEY_C) return;

        MinecraftClient mc = MeteorClient.mc;
        if (mc.player == null || mc.world == null || mc.currentScreen != null) return;
        if (!(mc.crosshairTarget instanceof EntityHitResult hit)) return;

        Entity entity = hit.getEntity();
        if (!(entity instanceof PlayerEntity player) || player == mc.player) return;

        String name = player.getName().getString();
        if (isFriend(player)) {
            removeName(name);
        } else {
            Friends friends = Friends.get();
            if (friends == null) return;
            if (friends.add(new Friend(player))) {
                feedback("§aAdded §f" + name + " §ato your friends.");
            } else {
                feedback("§cCould not add " + name + " as a friend.");
            }
        }
    }

    /** Friend ESP: always-on filled box, outline and tracer. */
    @EventHandler
    private void onRender3D(Render3DEvent event) {
        MinecraftClient mc = MeteorClient.mc;
        if (mc.player == null || mc.world == null) return;
        Friends friends = Friends.get();
        if (friends == null || friends.isEmpty()) return;

        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof PlayerEntity player)) continue;
            if (player == mc.player || !player.isAlive()) continue;
            if (!friends.isFriend(player)) continue;

            double px = MathHelper.lerp(event.tickDelta, player.lastRenderX, player.getX());
            double py = MathHelper.lerp(event.tickDelta, player.lastRenderY, player.getY());
            double pz = MathHelper.lerp(event.tickDelta, player.lastRenderZ, player.getZ());

            // Meteor's renderer uses world coordinates; only the interpolation
            // correction from the entity's current position is needed.
            double x = px - player.getX();
            double y = py - player.getY();
            double z = pz - player.getZ();
            Box box = player.getBoundingBox();
            event.renderer.box(x + box.minX, y + box.minY, z + box.minZ,
                x + box.maxX, y + box.maxY, z + box.maxZ,
                FILL, OUTLINE, ShapeMode.Both, 0);

            event.renderer.line(event.offsetX, event.offsetY, event.offsetZ,
                px, py + 1.6, pz, TRACER);
        }
    }

    private void clearName() {
        AddFriend module = Modules.get().get(AddFriend.class);
        if (module != null) module.clearName();
    }

    private void feedback(String message) {
        AddFriend module = Modules.get().get(AddFriend.class);
        if (module != null && module.showMessages()) {
            module.info(message);
        } else {
            MeteorClient.LOG.info("[AddFriend] " + message.replace("§f", "").replace("§a", "").replace("§c", ""));
        }
    }
}
