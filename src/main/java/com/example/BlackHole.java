package com.example;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.mojang.math.Transformation;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import org.joml.Quaternionf;
import org.joml.Vector3f;

// Black hole: travels from far away, lands on the target, digs a round crater,
// and keeps pulling blocks in (from all sides, including above) until nothing is left.
// Then it explodes and disappears.
public final class BlackHole {

	private static final double CORE_RADIUS = 6.0;
	private static final double RING_SIZE = 56.0;
	private static final double DISK_INNER = 8.0;
	private static final double DISK_OUTER = 24.0;
	private static final double VIEW = 200.0;          // far away, the hole is drawn at this distance (scaled)
	private static final double PULL = 3.2;
	private static final int FALL_TICKS = 200;         // 10 s from far away
	private static final int SPAWN_TICKS = 800;        // blocks keep being sucked for 40 s
	private static final double SUCK_RADIUS = 40.0;
	private static final int BLOCKS_EVERY = 1;
	private static final double CRATER_MAX = 80.0;
	private static final double CRATER_DEPTH = 12.0;
	private static final int CRATER_TICKS = 1200;
	private static final int THROWN_BLOCKS = 50;

	private static class Piece {
		double x, y, z, vx, vy, vz;
		final BlockState state;
		Piece(double x, double y, double z, BlockState state) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.state = state;
		}
	}

	private static class Hole {
		final ServerLevel level;
		final Vec3 start;
		final Vec3 target;
		final ServerPlayer player;
		final RandomSource random;
		final List<Display.ItemDisplay> displays = new ArrayList<>();
		final List<Piece> pieces = new ArrayList<>();
		Display.ItemDisplay core;
		Display.ItemDisplay ring;
		Vec3 center;
		int age = 0;
		int impactAge = -1;
		double craterR = 0;
		boolean displaysGone = false;
		boolean boomed = false;

		Hole(ServerLevel level, Vec3 start, Vec3 target, ServerPlayer player) {
			this.level = level;
			this.start = start;
			this.target = target;
			this.player = player;
			this.random = level.getRandom();
			this.center = start;
		}
	}

	private static final List<Hole> ACTIVE = new ArrayList<>();

	private BlackHole() {}

	public static void spawn(ServerLevel level, Vec3 start, Vec3 target, ServerPlayer player) {
		Hole h = new Hole(level, start, target, player);
		setForced(level, target, true);

		h.core = makeDisplay(level, ExampleMod.BH_SPHERE);
		h.core.setTransformation(new Transformation(new Vector3f(0, 0, 0), new Quaternionf(),
				new Vector3f((float) CORE_RADIUS * 2f, (float) CORE_RADIUS * 2f, (float) CORE_RADIUS * 2f),
				new Quaternionf()));
		level.addFreshEntity(h.core);
		h.displays.add(h.core);

		h.ring = makeDisplay(level, ExampleMod.BH_RING);
		h.ring.setBillboardConstraints(Display.BillboardConstraints.CENTER);
		h.ring.setTransformation(new Transformation(new Vector3f(0, 0, 0), new Quaternionf(),
				new Vector3f((float) RING_SIZE, (float) RING_SIZE, 1f), new Quaternionf()));
		level.addFreshEntity(h.ring);
		h.displays.add(h.ring);

		updateVisual(h, start);

		ACTIVE.add(h);
		level.playSound(null, start.x, start.y, start.z, SoundEvents.BEACON_ACTIVATE, SoundSource.BLOCKS, 4.0f, 0.4f);
	}

	// Keeps the hole visible at a distance: if it is farther than VIEW, it is drawn at VIEW,
	// scaled down by the same ratio, so it looks the same size it would from far away.
	// As it gets closer the scale goes back to 1, so it becomes the real hole.
	private static void updateVisual(Hole h, Vec3 real) {
		Vec3 eye = h.player.getEyePosition();
		Vec3 v = real.subtract(eye);
		double d = v.length();
		double f = d > VIEW ? VIEW / d : 1.0;
		Vec3 p = eye.add(v.scale(f));

		h.core.setPos(p.x, p.y, p.z);
		h.ring.setPos(p.x, p.y, p.z);
		h.core.setTransformation(new Transformation(new Vector3f(0, 0, 0), new Quaternionf(),
				new Vector3f((float) (CORE_RADIUS * 2 * f), (float) (CORE_RADIUS * 2 * f), (float) (CORE_RADIUS * 2 * f)),
				new Quaternionf()));
		h.ring.setTransformation(new Transformation(new Vector3f(0, 0, 0), new Quaternionf(),
				new Vector3f((float) (RING_SIZE * f), (float) (RING_SIZE * f), 1f), new Quaternionf()));
	}

	private static void setForced(ServerLevel level, Vec3 p, boolean forced) {
		int cx = ((int) Math.floor(p.x)) >> 4;
		int cz = ((int) Math.floor(p.z)) >> 4;
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				level.setChunkForced(cx + dx, cz + dz, forced);
			}
		}
	}

	private static Display.ItemDisplay makeDisplay(ServerLevel level, net.minecraft.world.item.Item item) {
		Display.ItemDisplay d = new Display.ItemDisplay(displayType("item_display"), level);
		d.setItemStack(new ItemStack(item));
		d.setBillboardConstraints(Display.BillboardConstraints.FIXED);
		return d;
	}

	@SuppressWarnings("unchecked")
	private static <T extends Display> EntityType<T> displayType(String name) {
		return (EntityType<T>) BuiltInRegistries.ENTITY_TYPE.getValue(
				Identifier.fromNamespaceAndPath("minecraft", name));
	}

	public static void tick(MinecraftServer server) {
		Iterator<Hole> it = ACTIVE.iterator();
		while (it.hasNext()) {
			Hole h = it.next();
			h.age++;

			if (h.impactAge < 0) {
				fall(h);
				continue;
			}

			int sinceImpact = h.age - h.impactAge;
			if (!h.displaysGone) {
				updateVisual(h, h.center);
			}
			growCrater(h);

			if (sinceImpact < SPAWN_TICKS) {
				spawnPieces(h);
			}
			disk(h);
			pullPieces(h);

			// Once no blocks are left to suck in, the hole explodes and disappears
			if (sinceImpact >= SPAWN_TICKS && h.pieces.isEmpty() && !h.boomed) {
				boom(h);
				h.boomed = true;
				for (Display.ItemDisplay d : h.displays) d.discard();
				h.displaysGone = true;
			}

			if (h.displaysGone && h.craterR >= CRATER_MAX) {
				setForced(h.level, h.target, false);
				it.remove();
			}
		}
	}

	// Travels from far away, speeding up as it comes in
	private static void fall(Hole h) {
		double t = Math.min(1.0, h.age / (double) FALL_TICKS);
		double eased = t * t;
		double x = lerp(h.start.x, h.target.x, eased);
		double y = lerp(h.start.y, h.target.y + CORE_RADIUS, eased);
		double z = lerp(h.start.z, h.target.z, eased);
		h.center = new Vec3(x, y, z);

		updateVisual(h, h.center);
		h.level.sendParticles(ParticleTypes.FLAME, x, y + CORE_RADIUS, z, 6, 2.0, 2.0, 2.0, 0.05);
		h.level.sendParticles(ParticleTypes.LARGE_SMOKE, x, y + CORE_RADIUS, z, 4, 2.0, 2.0, 2.0, 0.05);

		if (t >= 1.0) impact(h);
	}

	private static void impact(Hole h) {
		Vec3 t = h.target;
		h.impactAge = h.age;
		h.center = new Vec3(t.x, t.y + CORE_RADIUS, t.z);
		updateVisual(h, h.center);

		// Load every chunk the round crater will touch
		int cx = (int) Math.floor(t.x);
		int cz = (int) Math.floor(t.z);
		int R = (int) Math.ceil(CRATER_MAX);
		for (int chx = (cx - R) >> 4; chx <= (cx + R) >> 4; chx++) {
			for (int chz = (cz - R) >> 4; chz <= (cz + R) >> 4; chz++) {
				h.level.setChunkForced(chx, chz, true);
			}
		}

		h.level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, t.x, t.y + 1, t.z, 4, 3.0, 1.5, 3.0, 0.0);
		h.level.sendParticles(ParticleTypes.LARGE_SMOKE, t.x, t.y + 2, t.z, 220, 6.0, 2.5, 6.0, 0.1);
		h.level.sendParticles(ParticleTypes.FLAME, t.x, t.y + 1, t.z, 200, 6.0, 1.0, 6.0, 0.2);
		h.level.playSound(null, t.x, t.y, t.z, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 8.0f, 0.6f);
	}

	// Round crater: digs outward a little each tick, deepest in the middle
	private static void growCrater(Hole h) {
		if (h.craterR >= CRATER_MAX) return;
		double prev = h.craterR;
		double next = Math.min(CRATER_MAX, prev + CRATER_MAX / CRATER_TICKS * 1.2);
		h.craterR = next;

		Vec3 t = h.target;
		int cx = (int) Math.floor(t.x);
		int cz = (int) Math.floor(t.z);
		int base = (int) Math.floor(t.y);
		int R = (int) Math.ceil(next);

		for (int dx = -R; dx <= R; dx++) {
			for (int dz = -R; dz <= R; dz++) {
				double r = Math.sqrt(dx * dx + dz * dz);
				if (r < prev || r >= next) continue;
				double f = r / CRATER_MAX;
				int depth = (int) Math.round(CRATER_DEPTH * (1.0 - f * f));
				for (int dy = 1; dy >= -depth; dy--) {
					BlockPos p = new BlockPos(cx + dx, base + dy, cz + dz);
					BlockState s = h.level.getBlockState(p);
					if (s.isAir() || s.getDestroySpeed(h.level, p) < 0) continue;
					h.level.removeBlock(p, false);
				}
			}
		}

		if (next >= CRATER_MAX) {
			int Rf = (int) Math.ceil(CRATER_MAX);
			for (int chx = (cx - Rf) >> 4; chx <= (cx + Rf) >> 4; chx++) {
				for (int chz = (cz - Rf) >> 4; chz <= (cz + Rf) >> 4; chz++) {
					h.level.setChunkForced(chx, chz, false);
				}
			}
		}
	}

	// Takes real ground blocks near the hole as flying pieces, so you see them get sucked in
	private static void spawnPieces(Hole h) {
		RandomSource r = h.random;
		for (int i = 0; i < BLOCKS_EVERY; i++) {
			double ang = r.nextDouble() * Math.PI * 2.0;
			double rad = 10.0 + r.nextDouble() * (SUCK_RADIUS - 10.0);
			int x = (int) Math.floor(h.target.x + Math.cos(ang) * rad);
			int z = (int) Math.floor(h.target.z + Math.sin(ang) * rad);
			int y = (int) Math.floor(h.target.y) + 1;
			BlockPos p = new BlockPos(x, y, z);
			BlockState s = h.level.getBlockState(p);
			if (s.isAir() || s.getDestroySpeed(h.level, p) < 0) continue;
			h.pieces.add(new Piece(x + 0.5, y + 0.5, z + 0.5, s));
		}

		// Pieces from above, too
		for (int i = 0; i < BLOCKS_EVERY; i++) {
			double ang = r.nextDouble() * Math.PI * 2.0;
			double rad = r.nextDouble() * SUCK_RADIUS;
			double y = h.target.y + 15 + r.nextDouble() * 25;
			BlockState s = h.level.getBlockState(new BlockPos((int) h.target.x, (int) h.target.y, (int) h.target.z));
			if (s.isAir()) continue;
			h.pieces.add(new Piece(h.target.x + Math.cos(ang) * rad, y, h.target.z + Math.sin(ang) * rad, s));
		}
	}

	// Disk: a spinning ring of particles around the hole
	private static void disk(Hole h) {
		RandomSource r = h.random;
		for (int i = 0; i < 40; i++) {
			double rad = DISK_INNER + r.nextDouble() * (DISK_OUTER - DISK_INNER);
			double speed = 0.12 / Math.sqrt(rad);
			double ang = h.age * speed + r.nextDouble() * Math.PI * 2.0;
			double x = h.center.x + Math.cos(ang) * rad;
			double z = h.center.z + Math.sin(ang) * rad;
			double y = h.center.y + (r.nextDouble() - 0.5) * 0.8;
			double t = (rad - DISK_INNER) / (DISK_OUTER - DISK_INNER);
			int color = t < 0.4 ? 0xFFF2B3 : (t < 0.75 ? 0xFF8A2A : 0xB8360C);
			h.level.sendParticles(new DustParticleOptions(color, 1.6f), x, y, z, 1, 0, 0, 0, 0);
		}
	}

	// Each piece is pulled toward the center, faster as it gets closer
	private static void pullPieces(Hole h) {
		Iterator<Piece> it = h.pieces.iterator();
		while (it.hasNext()) {
			Piece p = it.next();
			double dx = h.center.x - p.x;
			double dy = h.center.y - p.y;
			double dz = h.center.z - p.z;
			double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

			// Inside the event horizon: the piece is gone
			if (dist < CORE_RADIUS + 1.0) {
				h.level.sendParticles(ParticleTypes.EXPLOSION, p.x, p.y, p.z, 1, 0, 0, 0, 0);
				it.remove();
				continue;
			}

			double accel = PULL / (dist * 0.1 + 1.0);
			p.vx += dx / dist * accel;
			p.vy += dy / dist * accel;
			p.vz += dz / dist * accel;
			p.vx *= 0.99;
			p.vy *= 0.99;
			p.vz *= 0.99;
			p.x += p.vx;
			p.y += p.vy;
			p.z += p.vz;

			h.level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, p.state),
					p.x, p.y, p.z, 1, 0, 0, 0, 0);
		}
	}

	// The final explosion: smoke, flame, and about 50 blocks thrown out
	private static void boom(Hole h) {
		Vec3 t = h.target;
		RandomSource r = h.random;
		int thrown = 0;
		for (int dx = -8; dx <= 8 && thrown < THROWN_BLOCKS; dx++) {
			for (int dz = -8; dz <= 8 && thrown < THROWN_BLOCKS; dz++) {
				BlockPos p = new BlockPos((int) t.x + dx, (int) t.y, (int) t.z + dz);
				BlockState s = h.level.getBlockState(p);
				if (s.isAir() || s.getDestroySpeed(h.level, p) < 0) continue;
				if (r.nextInt(5) == 0) {
					h.level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, s),
							p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, 1, 0, 0, 0, 1.6);
					thrown++;
				}
			}
		}
		h.level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, t.x, t.y + 2, t.z, 6, 4.0, 2.0, 4.0, 0.0);
		h.level.sendParticles(ParticleTypes.LARGE_SMOKE, t.x, t.y + 3, t.z, 300, 8.0, 3.0, 8.0, 0.1);
		h.level.sendParticles(ParticleTypes.FLAME, t.x, t.y + 2, t.z, 300, 8.0, 1.5, 8.0, 0.2);
		h.level.playSound(null, t.x, t.y, t.z, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 10.0f, 0.5f);
	}

	private static double lerp(double a, double b, double t) {
		return a + (b - a) * t;
	}
}
