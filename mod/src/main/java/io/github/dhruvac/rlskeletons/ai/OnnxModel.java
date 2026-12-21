package io.github.dhruvac.rlskeletons.ai;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dhruvac.rlskeletons.Protocol;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Map;

/**
 * The exported actor (trainer/export_onnx.py) in ONNX Runtime: raw observations [n, OBS_DIM] in,
 * one logit array per action head out; the action is the argmax of each head (= SB3's deterministic
 * predict). Observation normalization is part of the graph.
 *
 * On load it checks the model's metadata against this mod's protocol (version, observation size,
 * action dims, obs_mode) and re-runs the check inputs stored by the exporter, so a stale or broken
 * model fails loudly instead of steering skeletons with garbage.
 */
public final class OnnxModel implements AutoCloseable {
	static final String[] HEADS = {"movement", "fire", "lead"};
	private static final double CHECK_ATOL = 1.0E-4;
	private static final double CHECK_RTOL = 1.0E-5;

	private final OrtEnvironment env;
	private final OrtSession session;
	private final Map<String, String> metadata;

	public OnnxModel(byte[] model, String expectedObsMode) throws OrtException {
		this.env = OrtEnvironment.getEnvironment();
		OrtSession.SessionOptions options = new OrtSession.SessionOptions();
		// A 44-64-64-13 MLP: threads cost more than they save, and the server thread is the caller.
		options.setIntraOpNumThreads(1);
		options.setInterOpNumThreads(1);
		options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
		this.session = this.env.createSession(model, options);
		this.metadata = this.session.getMetadata().getCustomMetadata();
		try {
			this.checkMetadata(expectedObsMode);
			this.runChecks();
		} catch (RuntimeException | OrtException e) {
			this.close();
			throw e;
		}
	}

	public Map<String, String> metadata() {
		return this.metadata;
	}

	/** Actions for a batch of observations (each OBS_DIM long). */
	public Action[] act(float[][] observations) throws OrtException {
		float[][][] logits = this.logits(observations);
		Action[] actions = new Action[observations.length];
		for (int i = 0; i < actions.length; i++) {
			actions[i] = new Action(argmax(logits[0][i]), argmax(logits[1][i]), argmax(logits[2][i]));
		}
		return actions;
	}

	/** logits[head][row][choice] */
	float[][][] logits(float[][] observations) throws OrtException {
		int n = observations.length;
		FloatBuffer flat = FloatBuffer.allocate(n * Protocol.OBS_DIM);
		for (float[] o : observations) {
			if (o.length != Protocol.OBS_DIM) {
				throw new IllegalArgumentException("observation length " + o.length + ", expected " + Protocol.OBS_DIM);
			}
			flat.put(o);
		}
		flat.flip();
		try (OnnxTensor input = OnnxTensor.createTensor(this.env, flat, new long[] {n, Protocol.OBS_DIM});
			 OrtSession.Result result = this.session.run(Map.of("obs", input))) {
			float[][][] out = new float[HEADS.length][][];
			for (int h = 0; h < HEADS.length; h++) {
				out[h] = (float[][]) result.get(HEADS[h]).orElseThrow(() -> new IllegalStateException("model has no output"))
					.getValue();
			}
			return out;
		}
	}

	private void checkMetadata(String expectedObsMode) {
		expect("protocol_version", String.valueOf(Protocol.PROTOCOL_VERSION));
		expect("obs_dim", String.valueOf(Protocol.OBS_DIM));
		JsonArray dims = JsonParser.parseString(this.require("action_dims")).getAsJsonArray();
		int[] actual = new int[dims.size()];
		for (int i = 0; i < actual.length; i++) {
			actual[i] = dims.get(i).getAsInt();
		}
		if (!Arrays.equals(actual, Protocol.ACTION_DIMS)) {
			throw new IllegalStateException("policy action_dims " + Arrays.toString(actual) + ", mod expects " + Arrays.toString(Protocol.ACTION_DIMS));
		}
		expect("obs_mode", expectedObsMode);
	}

	private void runChecks() throws OrtException {
		JsonArray checks = JsonParser.parseString(this.require("checks")).getAsJsonArray();
		float[][] obs = new float[checks.size()][];
		for (int i = 0; i < obs.length; i++) {
			obs[i] = floats(checks.get(i).getAsJsonObject().getAsJsonArray("obs"));
		}
		float[][][] logits = this.logits(obs);
		for (int i = 0; i < obs.length; i++) {
			JsonObject check = checks.get(i).getAsJsonObject();
			for (int h = 0; h < HEADS.length; h++) {
				float[] expected = floats(check.getAsJsonArray(HEADS[h]));
				for (int k = 0; k < expected.length; k++) {
					double diff = Math.abs(logits[h][i][k] - expected[k]);
					if (diff > CHECK_ATOL + CHECK_RTOL * Math.abs(expected[k])) {
						throw new IllegalStateException("policy check " + i + " head " + HEADS[h] + " differs from the exporter by " + diff);
					}
				}
			}
		}
	}

	private void expect(String key, String value) {
		String actual = this.require(key);
		if (!actual.equals(value)) {
			throw new IllegalStateException("policy " + key + " is " + actual + ", mod expects " + value);
		}
	}

	private String require(String key) {
		String value = this.metadata.get(key);
		if (value == null) {
			throw new IllegalStateException("policy model has no '" + key + "' metadata (export it with trainer/export_onnx.py)");
		}
		return value;
	}

	private static float[] floats(JsonArray array) {
		float[] out = new float[array.size()];
		int i = 0;
		for (JsonElement e : array) {
			out[i++] = e.getAsFloat();
		}
		return out;
	}

	static int argmax(float[] values) {
		int best = 0;
		for (int i = 1; i < values.length; i++) {
			if (values[i] > values[best]) { // first index wins ties, like numpy/torch argmax
				best = i;
			}
		}
		return best;
	}

	@Override
	public void close() {
		try {
			this.session.close();
		} catch (OrtException e) {
			// nothing useful to do on shutdown
		}
	}
}
