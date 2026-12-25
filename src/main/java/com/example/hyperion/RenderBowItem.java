package com.example.hyperion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public class RenderBowItem extends BowItem {
    private static final float VOLLEY_SPEED = 2.0f;    // about 4 damage per arrow
    private static final float CHARGED_SPEED = 3.0f;   // about 6 damage on the first hit
    private static final float BOUNCE_DAMAGE = 8.0f;
    private static final float VULNERABLE_MULTIPLIER = 1.15f;
    private static final int STUN_TICKS = 3;           // 0.15 seconds
    private static final int VULNERABLE_TICKS = 100;   // 5 seconds

    private static final Set<Entity> VOLLEY = new HashSet<>();
    private static final Set<Entity> CHARGED = new HashSet<>();
    private static final Map<UUID, Long> LAST_VOLLEY = new HashMap<>();
    private static final Map<LivingEntity, Long> VULNERABLE = new HashMap<>();
    private static final List<Bounce> BOUNCES = new ArrayList<>();

    private static final class Bounce {
        final LivingEntity target;
        final ServerPlayer shooter;
        Entity arrow;
        int age;

        Bounce(LivingEntity target, ServerPlayer shooter) {
            this.target = target;
            this.shooter = shooter;
        }
    }

    public RenderBowItem(Properties properties) {
        super(properties);
    }

    /** Takes one arrow from the inventory. Creative players need none. */
    private static boolean useArrow(ServerPlayer player) {
        if (player.isCreative()) return true;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(Items.ARROW)) {
                stack.shrink(1);
                return true;
            }
        }
        return false;
    }

    /** Left click: three arrows, at most once per tick (0.05 seconds). */
    public static void volley(ServerPlayer player) {
        if (!player.getMainHandItem().is(ModItems.RENDER) || player.isSpectator()) return;
        if (!(player.level() instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        Long last = LAST_VOLLEY.get(player.getUUID());
        if (last != null && last == now || !useArrow(player)) return;
        LAST_VOLLEY.put(player.getUUID(), now);

        Vec3 look = player.getLookAngle();
        for (int angle = -6; angle <= 6; angle += 6) {
            Projectile arrow = Projectiles.shoot(level, player, "arrow",
                    look.yRot((float) Math.toRadians(angle)), VOLLEY_SPEED, 0.0f);
            if (arrow != null) VOLLEY.add(arrow);
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 0.8f, 1.4f);
    }

    /** Right click, held and released: the bouncing shot. */
    @Override
    public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int remainingTime) {
        float power = getPowerForTime(getUseDuration(stack, entity) - remainingTime);
        if (power < 0.9f || !(level instanceof ServerLevel server) || !(entity instanceof ServerPlayer player)) {
            return false;
        }
        if (!useArrow(player)) return false;
        Projectile arrow = Projectiles.shoot(server, player, "arrow", player.getLookAngle(), CHARGED_SPEED, 0.0f);
        if (arrow != null) CHARGED.add(arrow);
        server.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.WITHER_SHOOT, SoundSource.PLAYERS, 0.5f, 1.8f);
        return true;
    }

    public static float onDamage(LivingEntity victim, DamageSource source, float amount) {
        Entity direct = source.getDirectEntity();
        if (direct != null && VOLLEY.remove(direct)) {
            victim.invulnerableTime = 0; // so all three arrows can land
        }
        if (direct != null && CHARGED.remove(direct) && source.getEntity() instanceof ServerPlayer player) {
            BOUNCES.add(new Bounce(victim, player));
        }
        Long until = VULNERABLE.get(victim);
        if (until != null && victim.level().getGameTime() < until) {
            return amount * VULNERABLE_MULTIPLIER;
        }
        return amount;
    }

    public static void initialize() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            VOLLEY.removeIf(Entity::isRemoved);
            CHARGED.removeIf(Entity::isRemoved);
            VULNERABLE.entrySet().removeIf(entry -> entry.getKey().isRemoved()
                    || entry.getKey().level().getGameTime() >= entry.getValue());
            BOUNCES.removeIf(RenderBowItem::tickBounce);
        });
    }

    /** The arrow hops off the target twice. Returns true when it is finished. */
    private static boolean tickBounce(Bounce bounce) {
        LivingEntity target = bounce.target;
        if (!(target.level() instanceof ServerLevel level) || !target.isAlive() || bounce.shooter.isRemoved()) {
            if (bounce.arrow != null) bounce.arrow.discard();
            return true;
        }
        double top = target.getY() + target.getBbHeight();
        if (bounce.arrow == null) {
            bounce.arrow = Projectiles.create(level, "arrow");
            if (bounce.arrow == null) return true;
            bounce.arrow.noPhysics = true; // only for show: it never collides
            bounce.arrow.setNoGravity(true);
            bounce.arrow.setPos(target.getX(), top, target.getZ());
            level.addFreshEntity(bounce.arrow);
        }
        bounce.age++;
        double lift = Math.abs(Math.sin(Math.PI * bounce.age / 10.0)) * 2.5;
        bounce.arrow.setPos(target.getX(), top + lift, target.getZ());
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, target.getX(), top + lift, target.getZ(), 1, 0, 0, 0, 0);

        if (bounce.age % 10 != 0) return false;
        target.invulnerableTime = 0;
        target.hurtServer(level, level.damageSources().indirectMagic(bounce.shooter, bounce.shooter), BOUNCE_DAMAGE);
        if (bounce.age == 10) {
            target.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, STUN_TICKS, 9));
            target.setDeltaMovement(Vec3.ZERO);
            return false;
        }
        VULNERABLE.put(target, level.getGameTime() + VULNERABLE_TICKS);
        bounce.arrow.discard();
        return true;
    }
}
