package com.example.slenderflashlight;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * THE FOCUS BLINDS (server side). While a player holds the LEFT mouse button with a lit flashlight (state 2, sent by the client, see FlashlightNetwork)
 * and the beam points at a hostile mob (a narrow cone, a clear line, up to RANGE blocks):
 *  - the mob is slowed down a lot (Slowness) for as long as the beam stays on it (and a moment after);
 *  - a FLYING hostile mob (phantom, vex, blaze, ghast) turns back into the sky: it forgets the player and flies up and away for FLEE_TICKS.
 * Slenderman, the ender dragon and the wither are never touched.
 * The first time a hostile mob comes into view while the player holds a flashlight, the hint "Left click, and the focus blinds the enemy."
 * is shown at the bottom of the screen (once per player, it is remembered).
 */
@Mod.EventBusSubscriber(modid = SlenderFlashlightMod.ID)
public final class FlashlightBlind {
    public static final boolean ENABLED = true;
    /** how far the beam blinds (blocks). */
    private static final double RANGE = 16.0D;
    /** half of the angle of the cone in degrees (the whole cone is about 12): the size of the mob is added to it. */
    private static final double HALF_CONE_DEG = 6.0D;
    /** Slowness: the level (0 = I): 3 = IV, the mob walks about 2.5 times slower; it stays this many ticks after the beam leaves. */
    private static final int SLOW_LEVEL = 3;
    private static final int SLOW_TICKS = 12;
    /** the flying mobs fly away this long (ticks) after the last touch of the beam. */
    private static final int FLEE_TICKS = 100;
    /** the state of the flashlight must have been sent this recently (ticks): the message comes every 10 ticks. */
    private static final int STATE_MAX_AGE = 30;
    /** the distance at which a hostile mob counts as "met" for the hint (it must be seen). */
    private static final double HINT_RANGE = 24.0D;
    private static final String ROOT = "PlayerPersisted";
    private static final String HINT_KEY = "slenderflashlight_hint_done";

    private static final class Flee {
        long until;
        Vec3 from;
    }

    private static final Map<UUID, Flee> FLEEING = new HashMap<>();

    private FlashlightBlind() {}

    private static boolean immune(Entity e) {
        if (e instanceof EnderDragon || e instanceof WitherBoss) return true;
        try {
            return "slenderman".equals(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getNamespace());
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean flying(Mob m) {
        return m instanceof Phantom || m instanceof Vex || m instanceof Blaze || m instanceof Ghast;
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END || !event.side.isServer()) return;
        if (!(event.player instanceof ServerPlayer player) || !player.isAlive() || player.isSpectator()) return;
        try {
            if (player.tickCount % 10 == 0) hint(player);
            if (player.tickCount % 2 == 0) blind(player);
        } catch (Throwable t) {
            org.apache.logging.log4j.LogManager.getLogger("slenderflashlight").warn("flashlight blind failed", t);
        }
    }

    private static boolean focused(ServerPlayer p) {
        if (!FlashlightItem.isOn(p.getMainHandItem())) return false;
        CompoundTag data = p.getPersistentData();
        long now = p.level().getGameTime();
        return data.getInt(FlashlightNetwork.STATE_KEY) == 2 && now - data.getLong(FlashlightNetwork.TIME_KEY) <= STATE_MAX_AGE;
    }

    private static void blind(ServerPlayer p) {
        if (!focused(p)) return;
        Vec3 eye = p.getEyePosition();
        Vec3 look = p.getLookAngle();
        long now = p.level().getGameTime();
        AABB box = p.getBoundingBox().inflate(RANGE);
        for (Mob m : p.level().getEntitiesOfClass(Mob.class, box, e -> e.isAlive() && e instanceof Enemy && !immune(e))) {
            Vec3 to = m.getBoundingBox().getCenter().subtract(eye);
            double dist = to.length();
            if (dist > RANGE || dist < 0.5D) continue;
            double cos = look.dot(to) / dist;
            double angle = Math.toDegrees(Math.acos(Math.max(-1.0D, Math.min(1.0D, cos))));
            double size = Math.max(m.getBbWidth(), m.getBbHeight()) * 0.5D;
            double allowed = HALF_CONE_DEG + Math.toDegrees(Math.atan(size / dist));
            if (angle > allowed || !p.hasLineOfSight(m)) continue;
            m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, SLOW_TICKS, SLOW_LEVEL, false, false, false));
            if (flying(m)) {
                Flee f = FLEEING.computeIfAbsent(m.getUUID(), k -> new Flee());
                f.until = now + FLEE_TICKS;
                f.from = p.position();
            }
        }
    }

    /** every tick: the blinded flying mobs fly up and away and forget the player. */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END || FLEEING.isEmpty()) return;
        MinecraftServer server = event.getServer();
        Iterator<Map.Entry<UUID, Flee>> it = FLEEING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Flee> entry = it.next();
            Entity found = null;
            for (ServerLevel level : server.getAllLevels()) {
                found = level.getEntity(entry.getKey());
                if (found != null) break;
            }
            if (!(found instanceof Mob m) || !m.isAlive() || m.level().getGameTime() >= entry.getValue().until) {
                it.remove();
                continue;
            }
            Vec3 away = m.position().subtract(entry.getValue().from);
            double h = Math.sqrt(away.x * away.x + away.z * away.z);
            double ax = h < 0.01D ? 0.0D : away.x / h;
            double az = h < 0.01D ? 0.0D : away.z / h;
            m.setTarget(null);
            m.getNavigation().stop();
            Vec3 v = m.getDeltaMovement();
            m.setDeltaMovement(v.x * 0.9D + ax * 0.06D, Math.min(v.y * 0.9D + 0.05D, 0.4D), v.z * 0.9D + az * 0.06D);
            m.hasImpulse = true;
        }
    }

    // ------------------------------------------------------------------ the hint

    /** the first hostile mob in view while a flashlight is in the main hand: the hint, once for the player. */
    private static void hint(ServerPlayer p) {
        if (!(p.getMainHandItem().getItem() instanceof FlashlightItem)) return;
        CompoundTag data = p.getPersistentData();
        if (!data.contains(ROOT)) data.put(ROOT, new CompoundTag());
        CompoundTag root = data.getCompound(ROOT);
        if (root.getBoolean(HINT_KEY)) return;
        AABB box = p.getBoundingBox().inflate(HINT_RANGE);
        for (Mob m : p.level().getEntitiesOfClass(Mob.class, box, e -> e.isAlive() && e instanceof Enemy && !immune(e))) {
            if (p.hasLineOfSight(m)) {
                root.putBoolean(HINT_KEY, true);
                FlashlightNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), new FlashlightNetwork.HintMessage());
                return;
            }
        }
    }
}
