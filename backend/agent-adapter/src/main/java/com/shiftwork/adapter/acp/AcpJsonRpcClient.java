package com.shiftwork.adapter.acp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Bidirectional NDJSON JSON-RPC 2.0 client for Agent Client Protocol (ACP) subprocesses over stdio.
 */
public final class AcpJsonRpcClient implements AutoCloseable {

	private final JsonMapper json;
	private final BufferedWriter writer;
	private final BufferedReader reader;
	private final AtomicLong nextId = new AtomicLong(1);
	private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
	private final Consumer<JsonNode> notificationHandler;
	private final Function<JsonNode, JsonNode> serverRequestHandler;
	private final Thread readerThread;
	private volatile boolean closed;

	public AcpJsonRpcClient(
		Process process,
		JsonMapper json,
		Consumer<JsonNode> notificationHandler,
		Function<JsonNode, JsonNode> serverRequestHandler
	) {
		this.json = json;
		this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
		this.reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
		this.notificationHandler = notificationHandler;
		this.serverRequestHandler = serverRequestHandler;
		this.readerThread = Thread.ofVirtual().name("acp-rpc-reader").start(this::readLoop);
	}

	public JsonNode request(String method, Object params, long timeoutMs) throws Exception {
		long id = nextId.getAndIncrement();
		var future = new CompletableFuture<JsonNode>();
		pending.put(id, future);
		var payload = json.createObjectNode();
		payload.put("jsonrpc", "2.0");
		payload.put("id", id);
		payload.put("method", method);
		payload.set("params", params == null ? json.createObjectNode() : json.valueToTree(params));
		sendLine(payload);
		try {
			return future.get(Math.max(100L, timeoutMs), TimeUnit.MILLISECONDS);
		} catch (Exception ex) {
			pending.remove(id);
			throw ex;
		}
	}

	public void notify(String method, Object params) {
		try {
			var payload = json.createObjectNode();
			payload.put("jsonrpc", "2.0");
			payload.put("method", method);
			payload.set("params", params == null ? json.createObjectNode() : json.valueToTree(params));
			sendLine(payload);
		} catch (IOException ignored) {
			// Process may already be shutting down.
		}
	}

	private synchronized void sendLine(ObjectNode node) throws IOException {
		if (closed) {
			return;
		}
		writer.write(json.writeValueAsString(node));
		writer.write('\n');
		writer.flush();
	}

	private void readLoop() {
		try {
			String line;
			while (!closed && (line = reader.readLine()) != null) {
				String trimmed = line.strip();
				if (trimmed.isEmpty()) continue;
				JsonNode msg;
				try {
					msg = json.readTree(trimmed);
				} catch (Exception ignored) {
					continue;
				}
				if (msg.hasNonNull("id") && !msg.hasNonNull("method")) {
					long id = msg.path("id").asLong(-1);
					var future = pending.remove(id);
					if (future != null) {
						if (msg.hasNonNull("error")) {
							future.completeExceptionally(new AcpRpcException(
								msg.path("error").path("code").asInt(-32000),
								msg.path("error").path("message").asString("ACP RPC error")));
						} else {
							future.complete(msg.path("result"));
						}
					}
					continue;
				}
				if (msg.hasNonNull("id") && msg.hasNonNull("method")) {
					Thread.ofVirtual().start(() -> handleServerRequest(msg));
					continue;
				}
				if (msg.hasNonNull("method") && notificationHandler != null) {
					try {
						notificationHandler.accept(msg);
					} catch (RuntimeException ignored) {}
				}
			}
		} catch (IOException ignored) {
			// EOF closes pending futures below.
		} finally {
			failAllPending(new IOException("ACP stdio stream closed"));
		}
	}

	private void handleServerRequest(JsonNode msg) {
		JsonNode idNode = msg.get("id");
		var response = json.createObjectNode();
		response.put("jsonrpc", "2.0");
		response.set("id", idNode);
		try {
			JsonNode result = serverRequestHandler == null
				? json.valueToTree(Map.of())
				: serverRequestHandler.apply(msg);
			response.set("result", result == null ? json.createObjectNode() : result);
		} catch (Exception ex) {
			var err = json.createObjectNode();
			err.put("code", -32000);
			err.put("message", ex.getMessage() == null ? "Permission handler failed" : ex.getMessage());
			response.set("error", err);
		}
		try {
			sendLine(response);
		} catch (IOException ignored) {}
	}

	private void failAllPending(Exception ex) {
		for (var entry : pending.entrySet()) {
			if (pending.remove(entry.getKey(), entry.getValue())) {
				entry.getValue().completeExceptionally(ex);
			}
		}
	}

	@Override
	public void close() {
		closed = true;
		try {
			writer.close();
		} catch (IOException ignored) {}
		try {
			reader.close();
		} catch (IOException ignored) {}
		readerThread.interrupt();
		failAllPending(new IOException("ACP client closed"));
	}

	public static final class AcpRpcException extends RuntimeException {
		private final int code;

		public AcpRpcException(int code, String message) {
			super(message);
			this.code = code;
		}

		public int code() {
			return code;
		}
	}
}
