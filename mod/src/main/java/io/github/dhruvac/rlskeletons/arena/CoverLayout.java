package io.github.dhruvac.rlskeletons.arena;

import io.github.dhruvac.rlskeletons.config.RLConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * A cover layout for the arena (spec §14 M8): pillars and straight walls on the arena's block grid,
 * generated from a seed, plus the grid queries the arena and the opponent need (is a position free,
 * can the opponent walk straight from A to B, shortest path around the cover).
 *
 * Grid cell (gx, gz) is the block column x = gx - half, z = gz - half, for the interior x, z in
 * [-half, half - 1] (ArenaManager builds the barrier walls one block outside). Only the largest
 * 4-connected region of free cells counts as open floor, so the skeleton and the opponent always
 * spawn where they can reach each other.
 */
final class CoverLayout {
	/** Half-size of an entity's footprint used for free-space checks (players and skeletons are 0.6 wide). */
	static final double BODY = 0.35;

	private final int size;
	private final int half;
	private final boolean[] blocked;
	private final boolean[] open; // free and in the largest connected region
	private final List<int[]> blocks = new ArrayList<>(); // block columns (x, z) to place
	private int pillars;
	private int walls;

	private CoverLayout(int size) {
		this.size = size;
		this.half = size / 2;
		this.blocked = new boolean[size * size];
		this.open = new boolean[size * size];
	}

	/** A random layout; every count and position comes from {@code rng}. */
	static CoverLayout generate(RLConfig c, RandomSource rng) {
		CoverLayout l = new CoverLayout(c.arenaSize);
		int lo = c.coverWallMargin, hi = c.arenaSize - 1 - c.coverWallMargin; // grid cells allowed for cover
		l.pillars = between(rng, c.coverPillars);
		for (int i = 0; i < l.pillars; i++) {
			int w = rng.nextBoolean() ? 1 : 2;
			int gx = lo + rng.nextInt(hi - lo - w + 2);
			int gz = lo + rng.nextInt(hi - lo - w + 2);
			l.fill(gx, gz, w, w);
		}
		l.walls = between(rng, c.coverWalls);
		for (int i = 0; i < l.walls; i++) {
			int len = between(rng, c.coverWallLength);
			boolean alongX = rng.nextBoolean();
			int w = alongX ? len : 1, d = alongX ? 1 : len;
			int gx = lo + rng.nextInt(Math.max(1, hi - lo - w + 2));
			int gz = lo + rng.nextInt(Math.max(1, hi - lo - d + 2));
			l.fill(gx, gz, w, d);
		}
		l.findOpenRegion();
		return l;
	}

	private static int between(RandomSource rng, int[] range) {
		return range[0] + rng.nextInt(range[1] - range[0] + 1);
	}

	private void fill(int gx, int gz, int w, int d) {
		for (int x = gx; x < gx + w && x < this.size; x++) {
			for (int z = gz; z < gz + d && z < this.size; z++) {
				if (!this.blocked[x * this.size + z]) {
					this.blocked[x * this.size + z] = true;
					this.blocks.add(new int[] {x - this.half, z - this.half});
				}
			}
		}
	}

	private void findOpenRegion() {
		int[] label = new int[this.size * this.size];
		int best = 0, bestCount = 0, next = 0;
		for (int start = 0; start < label.length; start++) {
			if (this.blocked[start] || label[start] != 0) {
				continue;
			}
			int id = ++next, count = 0;
			ArrayDeque<Integer> queue = new ArrayDeque<>();
			queue.add(start);
			label[start] = id;
			while (!queue.isEmpty()) {
				int cell = queue.poll();
				count++;
				int x = cell / this.size, z = cell % this.size;
				for (int[] n : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
					int nx = x + n[0], nz = z + n[1];
					if (this.inside(nx, nz) && !this.blocked[nx * this.size + nz] && label[nx * this.size + nz] == 0) {
						label[nx * this.size + nz] = id;
						queue.add(nx * this.size + nz);
					}
				}
			}
			if (count > bestCount) {
				best = id;
				bestCount = count;
			}
		}
		for (int i = 0; i < label.length; i++) {
			this.open[i] = label[i] == best;
		}
	}

	/** Block columns (x, z) to fill with cover. */
	List<int[]> blocks() {
		return this.blocks;
	}

	int pillars() {
		return this.pillars;
	}

	int walls() {
		return this.walls;
	}

	private boolean inside(int gx, int gz) {
		return gx >= 0 && gz >= 0 && gx < this.size && gz < this.size;
	}

	private int gx(double x) {
		return Mth.floor(x) + this.half;
	}

	/** True if a body footprint centred at (x, z) touches only open cells. */
	boolean isFree(double x, double z) {
		for (int gx = this.gx(x - BODY); gx <= this.gx(x + BODY); gx++) {
			for (int gz = this.gx(z - BODY); gz <= this.gx(z + BODY); gz++) {
				if (!this.inside(gx, gz) || !this.open[gx * this.size + gz]) {
					return false;
				}
			}
		}
		return true;
	}

	/** True if a body can move in a straight line from a to b without touching cover (horizontal plane). */
	boolean canWalk(Vec3 a, Vec3 b) {
		double dx = b.x - a.x, dz = b.z - a.z;
		int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / 0.25));
		for (int i = 0; i <= steps; i++) {
			double t = (double) i / steps;
			if (!this.isFree(a.x + dx * t, a.z + dz * t)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Shortest 8-connected grid path from {@code from} to {@code to} (no cutting corners past cover), as
	 * cell centres at floor height y, starting with the cell after {@code from}'s. Empty if none.
	 */
	List<Vec3> path(Vec3 from, Vec3 to, double y) {
		int start = this.nearestOpen(from), goal = this.nearestOpen(to);
		List<Vec3> out = new ArrayList<>();
		if (start < 0 || goal < 0) {
			return out;
		}
		int[] prev = new int[this.size * this.size];
		java.util.Arrays.fill(prev, -1);
		prev[start] = start;
		ArrayDeque<Integer> queue = new ArrayDeque<>();
		queue.add(start);
		int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
		while (!queue.isEmpty() && prev[goal] < 0) {
			int cell = queue.poll();
			int x = cell / this.size, z = cell % this.size;
			for (int[] d : dirs) {
				int nx = x + d[0], nz = z + d[1];
				if (!this.inside(nx, nz) || !this.open[nx * this.size + nz] || prev[nx * this.size + nz] >= 0) {
					continue;
				}
				if (d[0] != 0 && d[1] != 0 && (!this.open[nx * this.size + z] || !this.open[x * this.size + nz])) {
					continue; // diagonal past a corner
				}
				prev[nx * this.size + nz] = cell;
				queue.add(nx * this.size + nz);
			}
		}
		if (prev[goal] < 0) {
			return out;
		}
		for (int cell = goal; cell != start; cell = prev[cell]) {
			out.add(new Vec3(cell / this.size - this.half + 0.5, y, cell % this.size - this.half + 0.5));
		}
		java.util.Collections.reverse(out);
		return out;
	}

	/** The open cell under p, or the nearest open cell within 2 blocks (an entity can straddle a corner). */
	private int nearestOpen(Vec3 p) {
		int px = this.gx(p.x), pz = this.gx(p.z);
		int best = -1;
		double bestD = Double.MAX_VALUE;
		for (int gx = px - 2; gx <= px + 2; gx++) {
			for (int gz = pz - 2; gz <= pz + 2; gz++) {
				if (this.inside(gx, gz) && this.open[gx * this.size + gz]) {
					double d = Mth.square(gx - this.half + 0.5 - p.x) + Mth.square(gz - this.half + 0.5 - p.z);
					if (d < bestD) {
						bestD = d;
						best = gx * this.size + gz;
					}
				}
			}
		}
		return best;
	}
}
