package io.github.dhruvac.rlskeletons.diag;

import io.github.dhruvac.rlskeletons.RLSkeletons;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Diagnostic for the M4 fake-vs-real player comparison (config {@code log_player_hits}). Logs one
 * line per damage event involving a player, as a player-taken hit (damage, blocked, knockback
 * displacement measured over the following ticks) or a player-dealt hit (damage). Lines start with
 * {@code rlskeletons-hit} so server/checks/m4_player_compare.py can parse them from the server log.
 */
public final class PlayerHitLogger {
	private static final int[] SAMPLE_TICKS = {5, 15};

	private record Pending(ServerPlayer player, String source, float base, float taken, boolean blocked, Vec3 start, int hitTick, double[] disp) {
	}

	private final List<Pending> pending = new ArrayList<>();
	private int tick;

	public void register() {
		ServerLivingEntityEvents.AFTER_DAMAGE.register(this::onAfterDamage);
		ServerTickEvents.END_SERVER_TICK.register(this::onTick);
	}

	private void onAfterDamage(LivingEntity entity, DamageSource source, float base, float taken, boolean blocked) {
		String src = source.typeHolder().getRegisteredName();
		if (entity instanceof ServerPlayer player) {
			this.pending.add(new Pending(player, src, base, taken, blocked, player.position(), this.tick, new double[SAMPLE_TICKS.length]));
		}
		if (source.getEntity() instanceof ServerPlayer attacker && source.getDirectEntity() == attacker) {
			RLSkeletons.LOGGER.info(String.format(Locale.ROOT,
				"rlskeletons-hit {\"kind\":\"dealt\",\"player\":\"%s\",\"fake\":%b,\"target\":\"%s\",\"source\":\"%s\",\"base\":%.3f,\"taken\":%.3f,\"blocked\":%b,\"tick\":%d}",
				attacker.getScoreboardName(), isFake(attacker), entity.getType().toShortString(), src, base, taken, blocked, this.tick));
		}
	}

	private void onTick(MinecraftServer server) {
		this.tick++;
		for (Iterator<Pending> it = this.pending.iterator(); it.hasNext(); ) {
			Pending p = it.next();
			int age = this.tick - p.hitTick;
			for (int i = 0; i < SAMPLE_TICKS.length; i++) {
				if (age == SAMPLE_TICKS[i]) {
					Vec3 d = p.player.position().subtract(p.start);
					p.disp[i] = Math.sqrt(d.x * d.x + d.z * d.z);
				}
			}
			if (age >= SAMPLE_TICKS[SAMPLE_TICKS.length - 1]) {
				RLSkeletons.LOGGER.info(String.format(Locale.ROOT,
					"rlskeletons-hit {\"kind\":\"taken\",\"player\":\"%s\",\"fake\":%b,\"source\":\"%s\",\"base\":%.3f,\"taken\":%.3f,\"blocked\":%b,\"kb5\":%.4f,\"kb15\":%.4f,\"tick\":%d}",
					p.player.getScoreboardName(), isFake(p.player), p.source, p.base, p.taken, p.blocked, p.disp[0], p.disp[1], p.hitTick));
				it.remove();
			}
		}
	}

	private static boolean isFake(ServerPlayer player) {
		return player.getClass() != ServerPlayer.class;
	}
}
