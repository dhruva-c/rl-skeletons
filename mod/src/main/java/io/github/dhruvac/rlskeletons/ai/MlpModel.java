package io.github.dhruvac.rlskeletons.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dhruvac.rlskeletons.Protocol;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The exported actor (policy.json from trainer/export_onnx.py), evaluated in plain Java: raw
 * observations [n, OBS_DIM] in, one logit array per action head out; the action is the argmax of each
 * head (= SB3's deterministic predict).
 *
 * The network is small (44 -> 64 -> 64 -> 13 for the shipped policy), so a forward pass is
 * normalize, then for each layer {@code out = activation(W · in + b)}, all in float32 like PyTorch.
 * This replaced ONNX Runtime, whose native libraries made the mod jar 57 MB (docs/DECISIONS.md).
 * The exporter's numpy copy of this math (mlp_forward) is checked against PyTorch on 40k inputs.
 *
 * On load it checks the metadata against this mod's protocol (version, observation size, action
 * dims, obs_mode) and re-runs the check inputs stored by the exporter, so a stale or broken policy
 * fails loudly instead of steering skeletons with garbage.
 */
public final class MlpModel {
	static final String[] HEADS = {"movement", "fire", "lead"};
	private static final int FORMAT = 1;
	private static final double CHECK_ATOL = 1.0E-4;
	private static final double CHECK_RTOL = 1.0E-5;

	private record Layer(int in, int out, float[] weight, float[] bias, String activation) {
		// weight is row-major [out][in], as torch.nn.Linear stores it
	}

	private final float[] mean;
	private final float[] std;
	private final float clip;
	private final Layer[] layers;
	private final int[] headOffsets;
	private final Map<String, String> metadata = new LinkedHashMap<>();

	public MlpModel(String json, String expectedObsMode) {
		JsonObject root = JsonParser.parseString(json).getAsJsonObject();
		int format = root.get("format").getAsInt();
		if (format != FORMAT) {
			throw new IllegalStateException("policy format " + format + ", mod reads " + FORMAT + " (re-export with trainer/export_onnx.py)");
		}
		for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("metadata").entrySet()) {
			this.metadata.put(e.getKey(), e.getValue().getAsString());
		}
		this.checkMetadata(expectedObsMode);

		JsonObject norm = root.getAsJsonObject("normalization");
		this.mean = floats(norm.getAsJsonArray("mean"), Protocol.OBS_DIM, "normalization mean");
		this.std = floats(norm.getAsJsonArray("std"), Protocol.OBS_DIM, "normalization std");
		this.clip = norm.get("clip").getAsFloat();

		JsonArray layerArray = root.getAsJsonArray("layers");
		this.layers = new Layer[layerArray.size()];
		int width = Protocol.OBS_DIM;
		for (int i = 0; i < this.layers.length; i++) {
			JsonObject l = layerArray.get(i).getAsJsonObject();
			int in = l.get("in").getAsInt();
			int out = l.get("out").getAsInt();
			String activation = l.get("activation").getAsString();
			if (in != width) {
				throw new IllegalStateException("policy layer " + i + " takes " + in + " inputs, previous layer gives " + width);
			}
			if (!activation.equals("tanh") && !activation.equals("relu") && !activation.equals("none")) {
				throw new IllegalStateException("policy layer " + i + " has unsupported activation " + activation);
			}
			this.layers[i] = new Layer(in, out, floats(l.getAsJsonArray("weight"), in * out, "layer " + i + " weight"),
				floats(l.getAsJsonArray("bias"), out, "layer " + i + " bias"), activation);
			width = out;
		}
		int total = Arrays.stream(Protocol.ACTION_DIMS).sum();
		if (width != total || !this.layers[this.layers.length - 1].activation().equals("none")) {
			throw new IllegalStateException("policy output is " + width + " logits, mod expects " + total + " (no activation)");
		}
		this.headOffsets = new int[Protocol.ACTION_DIMS.length + 1];
		for (int h = 0; h < Protocol.ACTION_DIMS.length; h++) {
			this.headOffsets[h + 1] = this.headOffsets[h] + Protocol.ACTION_DIMS[h];
		}
		this.runChecks(root.getAsJsonArray("checks"));
	}

	public Map<String, String> metadata() {
		return this.metadata;
	}

	/** Actions for a batch of observations (each OBS_DIM long). */
	public Action[] act(float[][] observations) {
		Action[] actions = new Action[observations.length];
		for (int i = 0; i < actions.length; i++) {
			float[] logits = this.logits(observations[i]);
			actions[i] = new Action(this.argmax(logits, 0), this.argmax(logits, 1), this.argmax(logits, 2));
		}
		return actions;
	}

	/** All heads' logits for one observation, concatenated (movement, fire, lead). */
	float[] logits(float[] observation) {
		if (observation.length != Protocol.OBS_DIM) {
			throw new IllegalArgumentException("observation length " + observation.length + ", expected " + Protocol.OBS_DIM);
		}
		float[] x = new float[Protocol.OBS_DIM];
		for (int i = 0; i < x.length; i++) {
			x[i] = Math.clamp((observation[i] - this.mean[i]) / this.std[i], -this.clip, this.clip);
		}
		for (Layer layer : this.layers) {
			float[] y = new float[layer.out()];
			for (int o = 0; o < layer.out(); o++) {
				float sum = layer.bias()[o];
				int row = o * layer.in();
				for (int i = 0; i < layer.in(); i++) {
					sum += layer.weight()[row + i] * x[i];
				}
				y[o] = switch (layer.activation()) {
					case "tanh" -> (float) Math.tanh(sum);
					case "relu" -> Math.max(sum, 0.0F);
					default -> sum;
				};
			}
			x = y;
		}
		return x;
	}

	/** Argmax within head h; the first index wins ties, like numpy/torch argmax. */
	private int argmax(float[] logits, int h) {
		int from = this.headOffsets[h];
		int best = 0;
		for (int i = 1; i < this.headOffsets[h + 1] - from; i++) {
			if (logits[from + i] > logits[from + best]) {
				best = i;
			}
		}
		return best;
	}

	private void checkMetadata(String expectedObsMode) {
		this.expect("protocol_version", String.valueOf(Protocol.PROTOCOL_VERSION));
		this.expect("obs_dim", String.valueOf(Protocol.OBS_DIM));
		JsonArray dims = JsonParser.parseString(this.require("action_dims")).getAsJsonArray();
		int[] actual = new int[dims.size()];
		for (int i = 0; i < actual.length; i++) {
			actual[i] = dims.get(i).getAsInt();
		}
		if (!Arrays.equals(actual, Protocol.ACTION_DIMS)) {
			throw new IllegalStateException("policy action_dims " + Arrays.toString(actual) + ", mod expects " + Arrays.toString(Protocol.ACTION_DIMS));
		}
		this.expect("obs_mode", expectedObsMode);
	}

	private void runChecks(JsonArray checks) {
		if (checks == null || checks.isEmpty()) {
			throw new IllegalStateException("policy has no check vectors (export it with trainer/export_onnx.py)");
		}
		for (int i = 0; i < checks.size(); i++) {
			JsonObject check = checks.get(i).getAsJsonObject();
			float[] logits = this.logits(floats(check.getAsJsonArray("obs"), Protocol.OBS_DIM, "check obs"));
			for (int h = 0; h < HEADS.length; h++) {
				int dim = Protocol.ACTION_DIMS[h];
				float[] expected = floats(check.getAsJsonArray(HEADS[h]), dim, "check " + HEADS[h]);
				for (int k = 0; k < dim; k++) {
					double diff = Math.abs(logits[this.headOffsets[h] + k] - expected[k]);
					if (!(diff <= CHECK_ATOL + CHECK_RTOL * Math.abs(expected[k]))) { // also catches NaN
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
			throw new IllegalStateException("policy has no '" + key + "' metadata (export it with trainer/export_onnx.py)");
		}
		return value;
	}

	private static float[] floats(JsonArray array, int expectedLength, String what) {
		if (array == null || array.size() != expectedLength) {
			throw new IllegalStateException("policy " + what + " has " + (array == null ? "no" : array.size()) + " values, expected " + expectedLength);
		}
		float[] out = new float[array.size()];
		int i = 0;
		for (JsonElement e : array) {
			out[i++] = e.getAsFloat();
		}
		return out;
	}

	@Override
	public String toString() {
		StringBuilder shape = new StringBuilder().append(Protocol.OBS_DIM);
		for (Layer l : this.layers) {
			shape.append('-').append(l.out());
		}
		return "MLP " + shape;
	}
}
