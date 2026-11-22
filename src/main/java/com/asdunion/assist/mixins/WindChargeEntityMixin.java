package com.asdunion.assist.mixins;

import com.asdunion.assist.modules.PerfectWindchargeBoost;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hooks the exact moment a wind charge bursts. */
@Mixin(WindChargeEntity.class)
public abstract class WindChargeEntityMixin {
    @Inject(method = "createExplosion(Lnet/minecraft/util/math/Vec3d;)V", at = @At("HEAD"))
    private void onWindBurstStart(Vec3d pos, CallbackInfo ci) {
        PerfectWindchargeBoost.onBurstStart();
    }

    @Inject(method = "createExplosion(Lnet/minecraft/util/math/Vec3d;)V", at = @At("TAIL"))
    private void onWindBurstEnd(Vec3d pos, CallbackInfo ci) {
        WindChargeEntity self = (WindChargeEntity) (Object) this;
        PerfectWindchargeBoost.onBurstEnd(pos, self.getOwner());
    }
}
