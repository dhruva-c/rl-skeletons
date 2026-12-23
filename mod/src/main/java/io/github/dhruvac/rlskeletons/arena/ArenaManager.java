package io.github.dhruvac.rlskeletons.arena;

import com.google.gson.JsonObject;
import io.github.dhruvac.rlskeletons.RLSkeletons;
import io.github.dhruvac.rlskeletons.ai.Action;
import io.github.dhruvac.rlskeletons.ai.BridgePolicy;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonAccess;
import io.github.dhruvac.rlskeletons.ai.RLSkeletonGoal;
import io.github.dhruvac.rlskeletons.bridge.EnvBridge;
import io.github.dhruvac.rlskeletons.config.RLConfig;
import io.github.dhruvac.rlskeletons.obs.MotionTracker;
import io.github.dhruvac.rlskeletons.obs.ObservationBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Runs episodes in train and vanilla mode (spec §9, §10): builds the arena, resets it on request,
 * counts events, detects the end of an episode and exchanges messages with Python in lockstep.
 *
 * Everything happens at the end of a server tick, when all entities have moved. On a decision tick
 * the server thread sends a step message and blocks until Python's action arrives, so the game
 * never advances while Python is thinking.
 */
public final class ArenaManager {
	private enum State { IDLE, RESETTING, RUNNING }

	private static final Item[][] ARMOR_SETS = {
		{},
		{Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS},
		{Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS},
	};
	private static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

	private final RLConfig config;
	private final @Nullable BridgePolicy policy; // null in vanilla mode
	private final EnvBridge bridge;
	private final EpisodeEvents events = new EpisodeEvents();
	private final ArrowTracker arrows = new ArrowTracker(this.events);
	private final ObservationBuilder observations;

	private MinecraftServer server;
	private ServerLevel level;
	private int standY;
	private AABB arenaBox;

	private State state = State.IDLE;
	private int episode;
	private long seed;
	private int curriculumLevel;
	private int episodeTicks;
	private int ticksSinceSeen;
	private int seq;
	private Action lastAction = Action.HOLD;
	private boolean opponentKilled;
	private float opponentHealth;
	private float skeletonHealth;
	private @Nullable AbstractSkeleton skeleton;
	private @Nullable ServerPlayer opponent;
	private @Nullable OpponentController controller;

	// cover (M8)
	private double coverProb;
	private BlockState coverState;
	private @Nullable CoverLayout cover;
	private final List<BlockPos> placedCover = new ArrayList<>();

	// line-of-sight statistics for the current episode (M8 evaluation)
	private int losTicks, losLosses, regainCount, regainTicks, reloadTicks, hiddenReloadTicks, unseenStreak;
	private boolean hadLos;
	private int lastShotTick = Integer.MIN_VALUE / 2;

	public ArenaManager(RLConfig config, @Nullable BridgePolicy policy) throws IOException {
		this.config = config;
		this.policy = policy;
		this.observations = new ObservationBuilder(config.obsMode);
		this.curriculumLevel = config.curriculumLevel;
		this.coverProb = config.coverProb;
		this.bridge = new EnvBridge(config.bridgePort);
	}

	public void register() {
		ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPING.register(s -> this.bridge.close());
		ServerTickEvents.END_SERVER_TICK.register(this::onEndTick);
		ServerEntityEvents.ENTITY_LOAD.register(this::onEntityLoad);
		ServerLivingEntityEvents.AFTER_DAMAGE.register(this::onAfterDamage);
		ServerLivingEntityEvents.ALLOW_DEATH.register(this::allowDeath);
	}

	// ---------------------------------------------------------------- world setup

	private void onServerStarted(MinecraftServer server) {
		this.server = server;
		this.level = server.overworld();
		CommandSourceStack source = server.createCommandSourceStack().withSuppressedOutput();
		for (String command : new String[] {
			"gamerule advance_time false", "time set midnight", "gamerule advance_weather false", "weather clear",
			"gamerule spawn_mobs false", "gamerule spawn_patrols false", "gamerule spawn_wandering_traders false",
			"gamerule natural_health_regeneration false", "gamerule mob_drops false", "gamerule show_death_messages false",
			"difficulty " + this.config.difficulty,
		}) {
			server.getCommands().performPrefixedCommand(source, command);
		}

		int half = this.config.arenaSize / 2;
		for (int cx = (-half - 1) >> 4; cx <= half >> 4; cx++) {
			for (int cz = (-half - 1) >> 4; cz <= half >> 4; cz++) {
				this.level.setChunkForced(cx, cz, true);
				this.level.getChunk(cx, cz); // load now
			}
		}
		this.standY = this.level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
		// Interior blocks x, z in [-half, half - 1]; barrier walls one block outside.
		for (int y = this.standY; y < this.standY + this.config.arenaWallHeight; y++) {
			for (int i = -half - 1; i <= half; i++) {
				this.level.setBlock(new BlockPos(i, y, -half - 1), Blocks.BARRIER.defaultBlockState(), 2);
				this.level.setBlock(new BlockPos(i, y, half), Blocks.BARRIER.defaultBlockState(), 2);
				this.level.setBlock(new BlockPos(-half - 1, y, i), Blocks.BARRIER.defaultBlockState(), 2);
				this.level.setBlock(new BlockPos(half, y, i), Blocks.BARRIER.defaultBlockState(), 2);
			}
		}
		Block coverBlock = BuiltInRegistries.BLOCK.getValue(Identifier.parse(this.config.coverBlock));
		if (coverBlock == Blocks.AIR || !coverBlock.defaultBlockState().isSolidRender()) { // a full opaque cube
			throw new IllegalStateException("cover_block " + this.config.coverBlock + " is not a full solid block");
		}
		this.coverState = coverBlock.defaultBlockState();
		this.arenaBox = new AABB(-half, this.standY - 2, -half, half, this.standY + 32, half);

		if (this.config.speedMode.equals("sprint")) {
			server.tickRateManager().requestGameToSprint(Integer.MAX_VALUE);
		} else {
			server.tickRateManager().setTickRate(this.config.tickRate);
		}
		RLSkeletons.LOGGER.info("Arena ready: {}x{} at floor y={}, difficulty {}, speed {} ({})",
			this.config.arenaSize, this.config.arenaSize, this.standY, this.config.difficulty, this.config.speedMode, this.config.tickRate);
	}

	// ---------------------------------------------------------------- tick / protocol

	private void onEndTick(MinecraftServer server) {
		if (this.level == null) {
			return;
		}
		if (!this.bridge.hasClient()) {
			if (this.state != State.IDLE) {
				this.endEpisode("client disconnected");
			}
			return;
		}
		try {
			switch (this.state) {
				case IDLE -> {
					JsonObject msg = this.bridge.receive(this.config.bridgeTimeoutMs);
					if (msg != null) {
						this.handleIdleMessage(msg);
					}
				}
				case RESETTING -> this.tryFinishReset();
				case RUNNING -> this.tickEpisode();
			}
		} catch (IOException e) {
			RLSkeletons.LOGGER.warn("Bridge error: {}", e.toString());
			this.endEpisode("bridge error");
		}
	}

	private void handleIdleMessage(JsonObject msg) throws IOException {
		String type = msg.get("type").getAsString();
		if (type.equals("reset")) {
			this.beginReset(msg);
		} else if (!type.equals("act")) { // a stray act after an episode ended is harmless
			RLSkeletons.LOGGER.warn("Unexpected message while idle: {}", type);
		}
	}

	private void beginReset(JsonObject msg) throws IOException {
		this.endEpisode(null);
		this.episode++;
		this.seed = msg.has("seed") && !msg.get("seed").isJsonNull() ? msg.get("seed").getAsLong() : this.config.seed + this.episode;
		if (msg.has("curriculum_level") && !msg.get("curriculum_level").isJsonNull()) {
			this.curriculumLevel = msg.get("curriculum_level").getAsInt();
		}
		if (msg.has("cover_prob") && !msg.get("cover_prob").isJsonNull()) {
			this.coverProb = msg.get("cover_prob").getAsDouble();
		}
		if (msg.has("difficulty") && !msg.get("difficulty").isJsonNull()) {
			// Skeletons read the difficulty when their weapon goal is set up (attack interval), and the
			// arena spawns a fresh skeleton every episode, so switching between episodes is safe.
			Difficulty difficulty = Difficulty.byName(msg.get("difficulty").getAsString());
			if (difficulty == null) {
				RLSkeletons.LOGGER.error("Unknown difficulty '{}' in reset; keeping {}", msg.get("difficulty").getAsString(), this.server.getWorldData().getDifficulty());
			} else if (difficulty != this.server.getWorldData().getDifficulty()) {
				this.server.setDifficulty(difficulty, true);
			}
		}
		this.state = State.RESETTING;
		this.tryFinishReset();
	}

	private void tryFinishReset() throws IOException {
		for (Entity e : this.level.getEntities((Entity) null, this.arenaBox.inflate(32), e -> !(e instanceof Player))) {
			e.discard();
		}
		ServerPlayer opp = this.server.getPlayerList().getPlayerByName(this.config.opponentName);
		if (opp == null || opp.isRemoved()) {
			if (!CarpetOpponent.spawn(this.server, this.config.opponentName, new Vec3(0.5, this.standY, 0.5))) {
				RLSkeletons.LOGGER.error("Carpet refused to spawn fake player '{}'", this.config.opponentName);
			}
			return; // try again next tick
		}
		if (!opp.connection.hasClientLoaded()) {
			// A newly joined player can't be damaged until its client counts as loaded (60-tick timeout
			// for a fake player, ServerGamePacketListenerImpl); don't start an episode before that.
			return;
		}
		this.opponent = opp;

		this.setUpCover();
		CoverLayout cover = this.cover;
		RandomSource rng = RandomSource.create(this.seed);
		Vec3 skeletonPos, opponentPos;
		do {
			skeletonPos = this.randomSpawn(rng);
			opponentPos = this.randomSpawn(rng);
			double d = skeletonPos.distanceTo(opponentPos);
			if (d >= this.config.spawnMinDistance && d <= this.config.spawnMaxDistance
				&& (cover == null || cover.isFree(skeletonPos.x, skeletonPos.z) && cover.isFree(opponentPos.x, opponentPos.z))) {
				break;
			}
		} while (true);
		float skeletonYaw = rng.nextFloat() * 360.0F - 180.0F;
		float opponentYaw = rng.nextFloat() * 360.0F - 180.0F;
		int armor = rng.nextInt(ARMOR_SETS.length);

		this.resetOpponent(opp, opponentPos, opponentYaw, armor, rng.nextLong());
		this.skeleton = this.spawnSkeleton(skeletonPos, skeletonYaw, rng.nextLong(), opp);
		RLSkeletons.policy().episodeStarted(this.skeleton);
		RandomSource controllerRng = RandomSource.create(rng.nextLong());
		this.controller = new OpponentController(OpponentController.Params.sample(this.curriculumLevel, controllerRng, this.config),
			controllerRng, new CarpetOpponent(opp), this.config, cover);

		this.events.clear();
		this.arrows.clear();
		this.observations.reset();
		this.episodeTicks = 0;
		this.ticksSinceSeen = 0;
		this.opponentKilled = false;
		this.opponentHealth = opp.getHealth();
		this.skeletonHealth = this.skeleton.getHealth();
		this.lastAction = Action.HOLD;
		this.losTicks = this.losLosses = this.regainCount = this.regainTicks = this.reloadTicks = this.hiddenReloadTicks = this.unseenStreak = 0;
		this.hadLos = true;
		this.lastShotTick = Integer.MIN_VALUE / 2;
		this.state = State.RUNNING;
		RLSkeletons.LOGGER.info("Episode {} seed {} level {}: skeleton {} opponent {} armor {} params {} cover {}",
			this.episode, this.seed, this.curriculumLevel, fmt(skeletonPos), fmt(opponentPos), armor, this.controller.params().toJson(),
			cover == null ? "none" : cover.pillars() + " pillars, " + cover.walls() + " walls, " + cover.blocks().size() + " columns");

		JsonObject msg = new JsonObject();
		msg.addProperty("type", "obs");
		msg.addProperty("episode", this.episode);
		msg.addProperty("seed", this.seed);
		msg.addProperty("seq", ++this.seq);
		msg.add("obs", EnvBridge.toJson(this.observe()));
		JsonObject info = this.info();
		info.add("opponent", this.controller.params().toJson());
		info.addProperty("armor", armor);
		info.addProperty("difficulty", this.server.getWorldData().getDifficulty().getSerializedName());
		info.addProperty("mode", this.config.mode);
		info.addProperty("cover", cover != null);
		msg.add("info", info);
		this.bridge.send(msg);
		this.awaitAction();
	}

	private void tickEpisode() throws IOException {
		this.episodeTicks++;
		this.arrows.tick();
		AbstractSkeleton sk = this.skeleton;
		boolean death = sk == null || sk.isRemoved() || sk.isDeadOrDying();
		boolean kill = this.opponentKilled;
		this.events.death = death ? 1 : 0;
		this.events.kill = kill ? 1 : 0;
		boolean terminated = death || kill;
		boolean truncated = !terminated && this.episodeTicks >= this.config.episodeTimeoutTicks;
		if (!terminated && sk != null && this.controller != null && this.opponent != null) {
			this.controller.tick(this.opponent, sk);
		}
		if (!terminated && sk != null) {
			boolean los = sk.getSensing().hasLineOfSight(this.opponent);
			this.ticksSinceSeen = los ? 0 : this.ticksSinceSeen + 1;
			this.countLineOfSight(los);
		}
		if (!terminated && !truncated && this.episodeTicks % this.config.decisionInterval != 0) {
			return;
		}

		JsonObject msg = new JsonObject();
		msg.addProperty("type", "step");
		msg.addProperty("episode", this.episode);
		msg.addProperty("seq", ++this.seq);
		msg.add("obs", EnvBridge.toJson(this.observe()));
		msg.addProperty("terminated", terminated);
		msg.addProperty("truncated", truncated);
		msg.add("events", this.events.toJson());
		JsonObject info = this.info();
		info.add("shots", this.events.shots.deepCopy());
		if ((terminated || truncated) && this.controller != null) {
			info.add("opponent_stats", this.controller.stats());
			info.add("los_stats", this.losStats());
			if (this.config.logOpponent) {
				RLSkeletons.LOGGER.info("rlskeletons-opponent {}", this.controller.stats());
			}
		}
		msg.add("info", info);
		this.events.clear();
		this.bridge.send(msg);

		if (terminated || truncated) {
			this.endEpisode(null);
		} else {
			this.awaitAction();
		}
	}

	/** Blocks the server thread until Python answers the current seq with an act (or a reset). */
	private void awaitAction() throws IOException {
		long deadline = System.currentTimeMillis() + this.config.bridgeTimeoutMs;
		while (true) {
			int left = (int) Math.max(1, deadline - System.currentTimeMillis());
			JsonObject msg = this.bridge.receive(left);
			if (msg == null) {
				RLSkeletons.LOGGER.error("Bridge: no action within {} ms (episode {}, seq {}); holding the last action",
					this.config.bridgeTimeoutMs, this.episode, this.seq);
				return;
			}
			String type = msg.get("type").getAsString();
			if (type.equals("reset")) {
				this.beginReset(msg);
				return;
			}
			if (type.equals("act")) {
				if (msg.has("seq") && msg.get("seq").getAsInt() != this.seq) {
					continue; // a late answer to an earlier step
				}
				this.lastAction = Action.of(EnvBridge.intArray(msg.get("action")));
				if (this.policy != null && this.skeleton != null) {
					this.policy.set(this.skeleton, this.lastAction);
				}
				return;
			}
			RLSkeletons.LOGGER.warn("Unexpected message while waiting for an action: {}", type);
		}
	}

	private void endEpisode(@Nullable String reason) {
		if (this.state == State.IDLE) {
			return;
		}
		if (reason != null) {
			RLSkeletons.LOGGER.warn("Episode {} aborted: {}", this.episode, reason);
		}
		if (this.skeleton != null) {
			if (this.policy != null) {
				this.policy.clear(this.skeleton);
			}
			this.skeleton.discard();
			this.skeleton = null;
		}
		if (this.controller != null) {
			this.controller.stop();
			this.controller = null;
		}
		this.arrows.clear();
		this.state = State.IDLE;
	}

	// ---------------------------------------------------------------- observation helpers

	private float[] observe() {
		AbstractSkeleton sk = this.skeleton;
		if (sk == null || sk.isRemoved()) {
			return new float[io.github.dhruvac.rlskeletons.Protocol.OBS_DIM]; // terminal step after death
		}
		boolean los = sk.getSensing().hasLineOfSight(this.opponent);
		return this.observations.build(sk, this.opponent, los, los ? 0 : this.ticksSinceSeen, this.lastAction);
	}

	private JsonObject info() {
		JsonObject info = new JsonObject();
		info.addProperty("episode_ticks", this.episodeTicks);
		if (this.skeleton != null && this.opponent != null) {
			info.addProperty("distance", Math.round(this.skeleton.distanceTo(this.opponent) * 100.0) / 100.0);
			info.addProperty("has_target", this.skeleton.getTarget() == this.opponent);
		}
		return info;
	}

	// ---------------------------------------------------------------- cover and line of sight (M8)

	/**
	 * Removes the previous episode's cover and, with probability cover_prob, builds a new layout. The
	 * layout has its own RNG stream from the episode seed, and with cover_prob 0 no random number is
	 * drawn at all, so flat episodes replay exactly as before M8.
	 */
	private void setUpCover() {
		for (BlockPos pos : this.placedCover) {
			this.level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
		}
		this.placedCover.clear();
		this.cover = null;
		if (this.coverProb <= 0.0) {
			return;
		}
		// Hash the seed first: LegacyRandomSource is an LCG whose first output barely changes between
		// consecutive seeds, so an unmixed seed gave every episode in a block the same cover decision.
		RandomSource coverRng = RandomSource.create(RandomSupport.mixStafford13(this.seed ^ 0x636F766572L)); // "cover"
		if (coverRng.nextDouble() >= this.coverProb) {
			return;
		}
		this.cover = CoverLayout.generate(this.config, coverRng);
		for (int[] column : this.cover.blocks()) {
			for (int y = this.standY; y < this.standY + this.config.coverHeight; y++) {
				BlockPos pos = new BlockPos(column[0], y, column[1]);
				this.level.setBlock(pos, this.coverState, 2);
				this.placedCover.add(pos);
			}
		}
	}

	/**
	 * Per-tick line-of-sight bookkeeping. "Reloading" = within one bow attack interval (20 ticks on
	 * Hard, 40 otherwise, as in vanilla) after a shot; the same definition for the policy and vanilla.
	 */
	private void countLineOfSight(boolean los) {
		if (los) {
			this.losTicks++;
			if (!this.hadLos) {
				this.regainCount++;
				this.regainTicks += this.unseenStreak;
			}
			this.unseenStreak = 0;
		} else {
			if (this.hadLos) {
				this.losLosses++;
			}
			this.unseenStreak++;
		}
		this.hadLos = los;
		int interval = this.server.getWorldData().getDifficulty() == Difficulty.HARD ? 20 : 40;
		if (this.episodeTicks - this.lastShotTick <= interval) {
			this.reloadTicks++;
			if (!los) {
				this.hiddenReloadTicks++;
			}
		}
	}

	private JsonObject losStats() {
		JsonObject o = new JsonObject();
		o.addProperty("los_ticks", this.losTicks);
		o.addProperty("los_losses", this.losLosses);
		o.addProperty("regains", this.regainCount);
		o.addProperty("regain_ticks", this.regainTicks);
		o.addProperty("reload_ticks", this.reloadTicks);
		o.addProperty("hidden_reload_ticks", this.hiddenReloadTicks);
		return o;
	}

	// ---------------------------------------------------------------- spawning

	private Vec3 randomSpawn(RandomSource rng) {
		double lo = -this.config.arenaSize / 2.0 + this.config.spawnWallMargin;
		double hi = this.config.arenaSize / 2.0 - this.config.spawnWallMargin;
		return new Vec3(Mth.lerp(rng.nextDouble(), lo, hi), this.standY, Mth.lerp(rng.nextDouble(), lo, hi));
	}

	private AbstractSkeleton spawnSkeleton(Vec3 pos, float yaw, long entitySeed, ServerPlayer target) {
		AbstractSkeleton sk = EntityTypes.SKELETON.create(this.level, EntitySpawnReason.EVENT);
		if (sk != null && sk.getId() % 2 != 0) {
			// Mob.serverAiStep alternates full and partial goal updates on (tickCount + id) parity, which
			// changes how the mob's RNG is consumed. An even id makes every episode replay exactly from its
			// seed. The odd-id skeleton was never added to the level, so it is simply dropped.
			sk = EntityTypes.SKELETON.create(this.level, EntitySpawnReason.EVENT);
		}
		if (sk == null) {
			throw new IllegalStateException("could not create skeleton");
		}
		sk.snapTo(pos.x, pos.y, pos.z, yaw, 0.0F);
		sk.setYHeadRot(yaw);
		sk.setYBodyRot(yaw);
		sk.getRandom().setSeed(entitySeed); // arrow spread and other mob randomness follow the episode seed
		sk.setPersistenceRequired();
		sk.setCanPickUpLoot(false);
		sk.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW)); // triggers reassessWeaponGoal
		sk.setDropChance(EquipmentSlot.MAINHAND, 0.0F);
		this.level.addFreshEntity(sk);
		sk.setTarget(target);
		return sk;
	}

	private void resetOpponent(ServerPlayer opp, Vec3 pos, float yaw, int armor, long entitySeed) {
		opp.removeAllEffects();
		opp.clearFire();
		opp.stopUsingItem();
		opp.setHealth(opp.getMaxHealth());
		opp.getFoodData().setFoodLevel(20);
		opp.getFoodData().setSaturation(5.0F);
		opp.getInventory().clearContent();
		opp.getInventory().setSelectedSlot(0);
		opp.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
		opp.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
		for (int i = 0; i < ARMOR_SLOTS.length; i++) {
			opp.setItemSlot(ARMOR_SLOTS[i], ARMOR_SETS[armor].length == 0 ? ItemStack.EMPTY : new ItemStack(ARMOR_SETS[armor][i]));
		}
		opp.resetAttackStrengthTicker();
		opp.resetFallDistance();
		opp.setInvulnerableTime(0);
		opp.hurtTime = 0;
		opp.setDeltaMovement(Vec3.ZERO);
		opp.getRandom().setSeed(entitySeed);
		opp.teleportTo(this.level, pos.x, pos.y, pos.z, Set.of(), yaw, 0.0F, true);
		opp.setYHeadRot(yaw);
		opp.xo = pos.x;
		opp.yo = pos.y;
		opp.zo = pos.z;
		// The spawn point is on the floor, but onGround is only recomputed when the player next moves; without
		// this the first observation's target_on_ground depended on whether the opponent was airborne when the
		// previous episode ended, so an episode's replay depended on the one before it.
		opp.setOnGround(true);
		MotionTracker.reset(opp);
	}

	// ---------------------------------------------------------------- events

	private void onEntityLoad(Entity entity, ServerLevel level) {
		if (this.state != State.RUNNING || this.skeleton == null || !(entity instanceof AbstractArrow arrow) || arrow.getOwner() != this.skeleton) {
			return;
		}
		this.arrows.fired(arrow);
		this.lastShotTick = this.episodeTicks;
		RLSkeletonGoal goal = ((RLSkeletonAccess) this.skeleton).rlskeletons$goal();
		this.events.shot(goal == null ? 0.0F : goal.lastShotLeadSeconds(), this.skeleton.distanceTo(this.opponent));
		if (this.config.logShots) {
			RLSkeletons.LOGGER.info("arena shot: episode {} tick {} arrow pos {} motion {} opponent {}",
				this.episode, this.episodeTicks, arrow.position(), arrow.getDeltaMovement(), this.opponent.position());
		}
	}

	private void onAfterDamage(LivingEntity entity, DamageSource source, float baseDamage, float damageTaken, boolean blocked) {
		if (this.state != State.RUNNING) {
			return;
		}
		if (entity == this.opponent) {
			if (source.getDirectEntity() instanceof AbstractArrow arrow && this.arrows.isTracked(arrow)) {
				if (blocked) {
					this.events.arrowsBlocked++;
				}
				if (damageTaken > 0.0F) {
					this.arrows.hit(arrow);
				}
			}
			if (this.skeleton != null && source.getEntity() == this.skeleton && damageTaken > 0.0F) {
				float applied = Math.min(damageTaken, this.opponentHealth); // don't count overkill
				this.events.damageDealt += applied;
			}
			this.opponentHealth = Math.max(0.0F, this.opponentHealth - damageTaken);
		} else if (entity == this.skeleton && damageTaken > 0.0F) {
			this.events.damageTaken += Math.min(damageTaken, this.skeletonHealth);
			this.skeletonHealth = Math.max(0.0F, this.skeletonHealth - damageTaken);
		}
	}

	/** The opponent never really dies (Carpet would disconnect it): its death ends the episode instead. */
	private boolean allowDeath(LivingEntity entity, DamageSource source, float amount) {
		// Carpet capitalises fake player names ("opponent" -> "Opponent"), so compare case-insensitively.
		if (entity instanceof ServerPlayer p && (p == this.opponent || p.getName().getString().equalsIgnoreCase(this.config.opponentName))) {
			if (this.state == State.RUNNING) {
				this.opponentKilled = true;
			}
			p.setHealth(1.0F);
			return false;
		}
		return true;
	}

	private static String fmt(Vec3 v) {
		return String.format("(%.1f, %.1f)", v.x, v.z);
	}
}
