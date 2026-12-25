package com.example.hyperion;

import com.example.hyperion.mixin.MobAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/** Speed and knockback for every boss, and the custom behaviour of the blaze and skeleton. */
public final class BossAI {
    private static final float[] FASTER = {1.10f, 1.15f, 1.20f, 1.22f};
    private static final float[] ENDERMAN_SLOWER = {0.80f, 0.85f, 0.88f, 0.90f};

    private static final int SKELETON_SHOT = 48;   // vanilla is about 60 ticks, so 25% more shots
    private static final int BLAZE_CYCLE = 142;    // three fireballs; vanilla is about 178 ticks
    private static final int SPIN_EVERY = 240;
    private static final int SPIN_LENGTH = 40;

    public static final class State {
        int shot;
        int spinWait = SPIN_EVERY;
        int spinning;
        int dodgeWait;
        int strafe = 1;
    }

    public static void setUp(Mob boss, SlayerType type, int tier) {
        set(boss.getAttribute(Attributes.KNOCKBACK_RESISTANCE), 1.0);
        set(boss.getAttribute(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE), 1.0);
        AttributeInstance speed = boss.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            if (type == SlayerType.ENDERMAN) {
                // An angry enderman moves at 0.45: its 0.3 base plus a 0.15 bonus that is added later
                speed.setBaseValue(0.45 * ENDERMAN_SLOWER[tier - 1] - 0.15);
            } else {
                speed.setBaseValue(speed.getBaseValue() * FASTER[tier - 1]);
            }
        }
        if (type == SlayerType.BLAZE || type == SlayerType.SKELETON) {
            ((MobAccessor) boss).hyperion$goals().removeAllGoals(goal -> true);
        }
    }

    private static void set(AttributeInstance attribute, double value) {
        if (attribute != null) attribute.setBaseValue(value);
    }

    public static void tick(Mob boss, ServerPlayer player, SlayerType type, int tier, State state) {
        if (!(boss.level() instanceof ServerLevel level)) return;
        if (type == SlayerType.BLAZE) blaze(level, boss, player, tier, state);
        if (type == SlayerType.SKELETON) skeleton(level, boss, player, tier, state);
    }

    private static Vec3 aim(Mob boss, ServerPlayer player) {
        return new Vec3(player.getX() - boss.getX(), player.getY(0.5) - boss.getEyeY(), player.getZ() - boss.getZ());
    }

    private static void face(Mob boss, float yaw) {
        boss.setYRot(yaw);
        boss.setYBodyRot(yaw);
        boss.setYHeadRot(yaw);
    }

    private static float yawTo(Vec3 direction) {
        return (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
    }

    private static void blaze(ServerLevel level, Mob boss, ServerPlayer player, int tier, State state) {
        Vec3 toPlayer = aim(boss, player);
        Vec3 flat = new Vec3(toPlayer.x, 0, toPlayer.z);
        double distance = flat.length();
        Vec3 forward = distance > 0.1 ? flat.normalize() : Vec3.ZERO;
        Vec3 side = new Vec3(-forward.z, 0, forward.x);
        if (boss.getRandom().nextInt(50) == 0) state.strafe = -state.strafe;

        double speed = boss.getAttributeValue(Attributes.MOVEMENT_SPEED);
        double height = player.getY() + 1.8 - boss.getY();
        // Close in until 3 blocks away, weaving from side to side
        Vec3 wanted = forward.scale(distance > 3 ? speed : 0)
                .add(side.scale(state.strafe * speed * 0.45))
                .add(0, Math.max(-0.15, Math.min(0.15, height * 0.1)), 0);
        boss.setDeltaMovement(boss.getDeltaMovement().scale(0.6).add(wanted.scale(0.4)));
        face(boss, yawTo(toPlayer));

        state.shot++;
        if (state.shot == 46 || state.shot == 52 || state.shot == 58) {
            Projectiles.shoot(level, boss, "small_fireball", toPlayer.normalize(), 0.9f, 3.0f);
            level.playSound(null, boss.getX(), boss.getY(), boss.getZ(),
                    SoundEvents.WITHER_SHOOT, SoundSource.HOSTILE, 0.4f, 1.6f);
        }
        if (state.shot >= BLAZE_CYCLE) state.shot = 0;

        // Its own melee attack was removed with its other goals
        if (boss.tickCount % 20 == 0 && boss.distanceToSqr(player) < 4) {
            player.hurtServer(level, level.damageSources().mobAttack(boss), 1);
        }
    }

    private static void skeleton(ServerLevel level, Mob boss, ServerPlayer player, int tier, State state) {
        Vec3 toPlayer = aim(boss, player);
        double distance = Math.sqrt(boss.distanceToSqr(player));

        if (state.spinning > 0) {
            spin(level, boss, state);
            return;
        }
        if (tier >= 3 && --state.spinWait <= 0) {
            state.spinning = SPIN_LENGTH;
            state.spinWait = SPIN_EVERY;
            boss.getNavigation().stop();
            return;
        }

        face(boss, yawTo(toPlayer));
        if (distance > 10 || !boss.hasLineOfSight(player)) {
            if (boss.tickCount % 10 == 0) boss.getNavigation().moveTo(player, 1.0);
        } else {
            boss.getNavigation().stop();
        }

        // Sometimes hop back and to the side when the player gets close
        if (state.dodgeWait > 0) state.dodgeWait--;
        if (distance < 5 && state.dodgeWait == 0 && boss.onGround() && boss.getRandom().nextInt(10) == 0) {
            Vec3 away = new Vec3(-toPlayer.x, 0, -toPlayer.z).normalize();
            Vec3 side = new Vec3(-away.z, 0, away.x).scale(boss.getRandom().nextBoolean() ? 0.45 : -0.45);
            boss.setDeltaMovement(away.scale(0.55).add(side).add(0, 0.35, 0));
            state.dodgeWait = 60;
        }

        if (++state.shot >= SKELETON_SHOT && boss.hasLineOfSight(player)) {
            state.shot = 0;
            double flatDistance = Math.sqrt(toPlayer.x * toPlayer.x + toPlayer.z * toPlayer.z);
            Projectiles.shoot(level, boss, "arrow", toPlayer.add(0, flatDistance * 0.15, 0), 1.7f, 3.0f);
            level.playSound(null, boss.getX(), boss.getY(), boss.getZ(),
                    SoundEvents.ARROW_SHOOT, SoundSource.HOSTILE, 1.0f, 0.9f);
        }
    }

    /** Stands still and turns, firing three arrows every other tick. */
    private static void spin(ServerLevel level, Mob boss, State state) {
        state.spinning--;
        boss.getNavigation().stop();
        boss.setDeltaMovement(0, boss.getDeltaMovement().y, 0);
        float angle = (SPIN_LENGTH - state.spinning) * 9f;
        face(boss, angle * 3);
        // A short wind-up gives the player time to react
        if (state.spinning > SPIN_LENGTH - 10 || state.spinning % 2 != 0) return;
        for (int arrow = 0; arrow < 3; arrow++) {
            double radians = Math.toRadians(angle + arrow * 120);
            Projectiles.shoot(level, boss, "arrow",
                    new Vec3(-Math.sin(radians), 0.05, Math.cos(radians)), 1.5f, 0.5f);
        }
        level.playSound(null, boss.getX(), boss.getY(), boss.getZ(),
                SoundEvents.ARROW_SHOOT, SoundSource.HOSTILE, 0.8f, 1.3f);
    }
}
