package io.github.dhruvac.rlskeletons.bridge;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.dhruvac.rlskeletons.Protocol;
import io.github.dhruvac.rlskeletons.RLSkeletons;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * TCP server for the Python trainer (spec §10): one client at a time, newline-delimited JSON.
 * An acceptor thread does the version handshake; the server tick thread then sends and receives
 * with blocking calls (lockstep: the game does not advance while Python is thinking).
 *
 * Handshake: the client sends {"type":"hello","protocol_version","obs_dim","action_dims"}; the mod
 * replies the same with "ok": true, or "ok": false plus "error" and closes the connection.
 */
public final class EnvBridge implements Closeable {
	private static final Gson GSON = new Gson();
	private static final int HANDSHAKE_TIMEOUT_MS = 10000;

	private final ServerSocket serverSocket;
	private volatile @Nullable Connection connection;
	private volatile boolean closed;

	public EnvBridge(int port) throws IOException {
		this.serverSocket = new ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"));
		Thread acceptor = new Thread(this::acceptLoop, "rlskeletons-bridge-acceptor");
		acceptor.setDaemon(true);
		acceptor.start();
		RLSkeletons.LOGGER.info("Bridge listening on 127.0.0.1:{}", port);
	}

	public boolean hasClient() {
		return this.connection != null;
	}

	/**
	 * Waits up to timeoutMs for the next message. Returns null on timeout.
	 * @throws IOException if the client disconnected or sent garbage (the connection is dropped)
	 */
	public @Nullable JsonObject receive(int timeoutMs) throws IOException {
		Connection c = this.requireConnection();
		try {
			c.socket.setSoTimeout(timeoutMs);
			String line = c.reader.readLine();
			if (line == null) {
				throw new IOException("client closed the connection");
			}
			return JsonParser.parseString(line).getAsJsonObject();
		} catch (SocketTimeoutException e) {
			return null;
		} catch (IOException | RuntimeException e) {
			this.drop(c, e.toString());
			throw e instanceof IOException io ? io : new IOException(e);
		}
	}

	public void send(JsonObject message) throws IOException {
		Connection c = this.requireConnection();
		try {
			c.writer.write(GSON.toJson(message));
			c.writer.write('\n');
			c.writer.flush();
		} catch (IOException e) {
			this.drop(c, e.toString());
			throw e;
		}
	}

	private Connection requireConnection() throws IOException {
		Connection c = this.connection;
		if (c == null) {
			throw new IOException("no client connected");
		}
		return c;
	}

	private void acceptLoop() {
		while (!this.closed) {
			try {
				Socket socket = this.serverSocket.accept();
				socket.setTcpNoDelay(true);
				Connection c = new Connection(socket);
				if (this.handshake(c)) {
					Connection old = this.connection;
					this.connection = c;
					if (old != null) {
						this.drop(old, "replaced by a new client");
					}
					RLSkeletons.LOGGER.info("Bridge client connected from {}", socket.getRemoteSocketAddress());
				} else {
					c.close();
				}
			} catch (IOException e) {
				if (!this.closed) {
					RLSkeletons.LOGGER.warn("Bridge accept failed: {}", e.toString());
				}
			}
		}
	}

	private boolean handshake(Connection c) throws IOException {
		c.socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
		JsonObject reply = hello();
		String error = null;
		try {
			JsonObject hello = JsonParser.parseString(c.reader.readLine()).getAsJsonObject();
			if (!"hello".equals(hello.get("type").getAsString())) {
				error = "expected hello, got " + hello.get("type");
			} else if (hello.get("protocol_version").getAsInt() != Protocol.PROTOCOL_VERSION) {
				error = "protocol_version mismatch: client " + hello.get("protocol_version") + ", mod " + Protocol.PROTOCOL_VERSION;
			} else if (hello.get("obs_dim").getAsInt() != Protocol.OBS_DIM) {
				error = "obs_dim mismatch: client " + hello.get("obs_dim") + ", mod " + Protocol.OBS_DIM;
			} else if (!hello.get("action_dims").equals(reply.get("action_dims"))) {
				error = "action_dims mismatch: client " + hello.get("action_dims") + ", mod " + reply.get("action_dims");
			}
		} catch (RuntimeException | IOException e) {
			error = "bad hello: " + e;
		}
		reply.addProperty("ok", error == null);
		if (error != null) {
			reply.addProperty("error", error);
			RLSkeletons.LOGGER.error("Bridge handshake refused: {}", error);
		}
		c.writer.write(GSON.toJson(reply));
		c.writer.write('\n');
		c.writer.flush();
		return error == null;
	}

	private static JsonObject hello() {
		JsonObject o = new JsonObject();
		o.addProperty("type", "hello");
		o.addProperty("protocol_version", Protocol.PROTOCOL_VERSION);
		o.addProperty("obs_dim", Protocol.OBS_DIM);
		JsonArray dims = new JsonArray();
		for (int d : Protocol.ACTION_DIMS) {
			dims.add(d);
		}
		o.add("action_dims", dims);
		return o;
	}

	private void drop(Connection c, String reason) {
		if (this.connection == c) {
			this.connection = null;
		}
		RLSkeletons.LOGGER.warn("Bridge client dropped: {}", reason);
		c.close();
	}

	@Override
	public void close() {
		this.closed = true;
		Connection c = this.connection;
		if (c != null) {
			c.close();
		}
		try {
			this.serverSocket.close();
		} catch (IOException ignored) {
		}
	}

	public static JsonArray toJson(float[] values) {
		JsonArray a = new JsonArray(values.length);
		for (float v : values) {
			a.add(v);
		}
		return a;
	}

	public static int[] intArray(JsonElement e) {
		JsonArray a = e.getAsJsonArray();
		int[] out = new int[a.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = a.get(i).getAsInt();
		}
		return out;
	}

	private static final class Connection {
		final Socket socket;
		final BufferedReader reader;
		final BufferedWriter writer;

		Connection(Socket socket) throws IOException {
			this.socket = socket;
			this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
			this.writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
		}

		void close() {
			try {
				this.socket.close();
			} catch (IOException ignored) {
			}
		}
	}
}
