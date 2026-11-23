package com.asdunion.assist.modules;

import com.asdunion.assist.AsdUnionsAssist;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.packet.BrandCustomPayload;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.common.CustomPayloadC2SPacket;
import net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket;
import net.minecraft.network.packet.s2c.common.ResourcePackSendS2CPacket;
import net.minecraft.util.Identifier;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Makes the client look like a vanilla client to the server and records every
 * packet the server sends that could be used to identify a modified client.
 *
 * Everything is written to latest.log with the [AntiServerCheck] prefix.
 */
public class AntiServerCheck extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> spoofBrand = sgGeneral.add(new BoolSetting.Builder()
        .name("spoof-brand")
        .description("Replace the client brand payload with a vanilla one.")
        .defaultValue(true)
        .build()
    );

    private final Setting<String> brand = sgGeneral.add(new StringSetting.Builder()
        .name("brand")
        .description("The brand string sent to the server.")
        .defaultValue("vanilla")
        .visible(spoofBrand::get)
        .build()
    );

    private final Setting<Boolean> dedupeBrand = sgGeneral.add(new BoolSetting.Builder()
        .name("deduplicate-brand")
        .description("Only send one brand payload per connection. Multiple brand packets are a vanilla mismatch.")
        .defaultValue(true)
        .visible(spoofBrand::get)
        .build()
    );

    private final Setting<Boolean> blockChannels = sgGeneral.add(new BoolSetting.Builder()
        .name("block-mod-channels")
        .description("Drop outgoing custom payload channels that reveal Fabric/Forge/Meteor/etc.")
        .defaultValue(true)
        .build()
    );

    private final Setting<List<String>> blockedKeywords = sgGeneral.add(new StringListSetting.Builder()
        .name("blocked-channels")
        .description("Outgoing channels containing any of these keywords are blocked.")
        .defaultValue("fabric", "forge", "meteor", "baritone", "c:register", "c:version")
        .visible(blockChannels::get)
        .build()
    );

    private final Setting<Boolean> logOutgoing = sgGeneral.add(new BoolSetting.Builder()
        .name("log-outgoing")
        .description("Log outgoing custom payloads so you can see what the server receives.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> logIncoming = sgGeneral.add(new BoolSetting.Builder()
        .name("log-incoming")
        .description("Log incoming custom payloads: these are the server's client checks/probes.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> logAllPackets = sgGeneral.add(new BoolSetting.Builder()
        .name("log-all-packets")
        .description("Also log every other packet class. Very noisy, use briefly to inspect a check.")
        .defaultValue(false)
        .build()
    );

    private final Set<ClientConnection> brandSent = Collections.newSetFromMap(new WeakHashMap<>());

    public AntiServerCheck() {
        super(AsdUnionsAssist.CATEGORY, "anti-server-check",
            "Spoofs a vanilla client brand, hides mod channels and logs every server check.");
        runInMainMenu = true;
    }

    @Override
    public void onDeactivate() {
        brandSent.clear();
    }

    private void log(String message) {
        meteordevelopment.meteorclient.MeteorClient.LOG.info("[AntiServerCheck] " + message);
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!isActive()) return;
        Packet<?> packet = event.packet;

        if (!(packet instanceof CustomPayloadC2SPacket payload)) {
            if (logAllPackets.get()) log("C2S " + packet.getClass().getSimpleName());
            return;
        }

        Identifier id = payload.payload().getId().id();
        if (logOutgoing.get()) {
            log("C2S payload channel=" + id + " type=" + payload.payload().getClass().getSimpleName()
                + " data=" + payload.payload());
        }

        // A vanilla client sends minecraft:register. Dropping it entirely is a
        // mismatch, so rebuild it with only the channels a vanilla client would
        // register (i.e. none of the Fabric/Meteor ones).
        if (id.equals(Identifier.of("minecraft", "register"))) {
            CustomPayload clean = sanitizedRegister(payload.payload());
            if (clean != null) {
                log("Register payload sanitized (mod channels removed)");
                event.sendSilently(new CustomPayloadC2SPacket(clean));
            } else {
                log("Register payload blocked (could not rebuild)");
            }
            event.cancel();
            return;
        }

        // Brand must be handled BEFORE channel blocking: a vanilla client always
        // sends one, so dropping it is itself a detection signal.
        if (id.equals(BrandCustomPayload.ID.id())) {
            if (spoofBrand.get()) {
                if (dedupeBrand.get() && !brandSent.add(event.connection)) {
                    log("BLOCKED duplicate brand payload");
                    event.cancel();
                    return;
                }
                log("Brand spoofed: " + brand.get());
                event.sendSilently(new CustomPayloadC2SPacket(new BrandCustomPayload(brand.get())));
                event.cancel();
            }
            return;
        }

        if (blockChannels.get()) {
            for (String keyword : blockedKeywords.get()) {
                if (id.toString().toLowerCase().contains(keyword.toLowerCase())) {
                    log("BLOCKED outgoing channel " + id + " (matched " + keyword + ")");
                    event.cancel();
                    return;
                }
            }
        }
    }

    /** Rebuild a registration payload with only non-modded channels. */
    private CustomPayload sanitizedRegister(CustomPayload original) {
        try {
            Class<?> clazz = original.getClass();
            Object id = null;
            java.util.List<?> channels = null;
            for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
                f.setAccessible(true);
                Object value = f.get(original);
                if (value instanceof java.util.List<?> list) channels = list;
                else if (value != null && id == null && value.getClass().getName().contains("Identifier")) id = value;
            }
            if (id == null || channels == null) return null;

            java.util.List<Object> clean = new java.util.ArrayList<>();
            for (Object channel : channels) {
                String name = String.valueOf(channel);
                boolean modded = false;
                for (String keyword : blockedKeywords.get()) {
                    if (name.toLowerCase().contains(keyword.toLowerCase())) { modded = true; break; }
                }
                if (!modded) clean.add(channel);
            }

            for (java.lang.reflect.Constructor<?> ctor : clazz.getConstructors()) {
                if (ctor.getParameterCount() != 2) continue;
                Object[] args = { id, clean };
                try {
                    return (CustomPayload) ctor.newInstance(args);
                } catch (ReflectiveOperationException ignored) { }
            }
        } catch (ReflectiveOperationException e) {
            log("Register sanitize failed: " + e);
        }
        return null;
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (!isActive()) return;
        Packet<?> packet = event.packet;

        if (packet instanceof CustomPayloadS2CPacket payload) {
            Identifier id = payload.payload().getId().id();
            if (logIncoming.get()) {
                String channel = id.toString().toLowerCase();
                boolean probe = channel.contains("modapi") || channel.contains("badlion")
                    || channel.contains("fabric") || channel.contains("forge")
                    || channel.contains("meteor") || channel.contains("vv:");
                log((probe ? "MOD/CLIENT PROBE! " : "SERVER PAYLOAD ") + "channel=" + id
                    + " type=" + payload.payload().getClass().getSimpleName()
                    + " data=" + payload.payload());
            }
            // Never let a mod-API probe reach any handler that might answer it.
            if (id.toString().toLowerCase().contains("modapi")) {
                event.cancel();
                log("Cancelled client-identification probe " + id);
            }
            return;
        }

        if (packet instanceof ResourcePackSendS2CPacket pack) {
            log("SERVER CHECK? resource pack request: " + pack.url());
            return;
        }

        if (logAllPackets.get()) log("S2C " + packet.getClass().getSimpleName());
    }
}
