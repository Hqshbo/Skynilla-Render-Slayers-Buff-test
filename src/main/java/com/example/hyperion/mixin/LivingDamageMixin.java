package com.example.hyperion.mixin;

import com.example.hyperion.RenderBowItem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(LivingEntity.class)
public abstract class LivingDamageMixin {
    @ModifyVariable(method = "hurtServer", at = @At("HEAD"), argsOnly = true)
    private float hyperion$renderBowDamage(float amount, ServerLevel level, DamageSource source) {
        return RenderBowItem.onDamage((LivingEntity) (Object) this, source, amount);
    }
}
