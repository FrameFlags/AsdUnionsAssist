package com.asdunion.assist.mixin;

import com.asdunion.spearaddon.LungeHungerState;
import net.minecraft.entity.player.HungerManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Negates the exhaustion added by a Lunge jab while the spear module has the
 * toggle enabled. In singleplayer/LAN this also affects the integrated server;
 * on a remote server only this client's copy is touched.
 */
@Mixin(HungerManager.class)
public class HungerManagerMixin {
    @Inject(method = "addExhaustion", at = @At("HEAD"), cancellable = true)
    private void onAddExhaustion(float amount, CallbackInfo ci) {
        if (LungeHungerState.isSuppressed()) ci.cancel();
    }
}
