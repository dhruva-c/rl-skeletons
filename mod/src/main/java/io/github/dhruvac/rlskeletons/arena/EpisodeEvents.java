package io.github.dhruvac.rlskeletons.arena;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Raw event counts since the last step message (spec §10). Python turns them into reward. */
final class EpisodeEvents {
	double damageDealt;
	double damageTaken;
	int kill;
	int death;
	int arrowsFired;
	int arrowsHit;
	int arrowsMissed;
	int arrowsBlocked;
	final JsonArray shots = new JsonArray();

	void shot(float leadSeconds, double distance) {
		JsonObject s = new JsonObject();
		s.addProperty("lead", leadSeconds);
		s.addProperty("distance", Math.round(distance * 100.0) / 100.0);
		this.shots.add(s);
	}

	JsonObject toJson() {
		JsonObject e = new JsonObject();
		e.addProperty("damage_dealt", this.damageDealt);
		e.addProperty("damage_taken", this.damageTaken);
		e.addProperty("kill", this.kill);
		e.addProperty("death", this.death);
		e.addProperty("arrows_fired", this.arrowsFired);
		e.addProperty("arrows_hit", this.arrowsHit);
		e.addProperty("arrows_missed", this.arrowsMissed);
		e.addProperty("arrows_blocked", this.arrowsBlocked);
		return e;
	}

	void clear() {
		this.damageDealt = 0;
		this.damageTaken = 0;
		this.kill = 0;
		this.death = 0;
		this.arrowsFired = 0;
		this.arrowsHit = 0;
		this.arrowsMissed = 0;
		this.arrowsBlocked = 0;
		while (!this.shots.isEmpty()) {
			this.shots.remove(0);
		}
	}
}
