package com.shiftwork.chat.content;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ChatModels.ChatContentPart;
import com.shiftwork.domain.ChatModels.ContentProvenance;
import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.domain.ToolKind;
import com.shiftwork.security.OutputRedactor;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strictly validates, redacts, size-caps, and binds provenance for versioned
 * {@link ChatContentPart} payloads before persistence or SSE emission.
 */
@Component
public class ChatContentPartValidator {
	public static final int SUPPORTED_VERSION = 1;
	public static final int MAX_PARTS_PER_MESSAGE = 16;
	public static final int MAX_DASHBOARD_CHILDREN = 12;
	public static final int MAX_PAYLOAD_BYTES = 131_072;
	public static final int MAX_TEXT_CHARS = 32_000;
	public static final int MAX_TABLE_COLS = 25;
	public static final int MAX_TABLE_ROWS = 200;
	public static final int MAX_CELL_CHARS = 500;
	public static final int MAX_CHART_SERIES = 12;
	public static final int MAX_CHART_POINTS = 200;
	public static final int MAX_METRIC_CARDS = 12;
	public static final int MAX_TITLE_CHARS = 300;

	public static final Set<String> ALLOWED_TYPES = Set.of(
		"text", "table", "chart", "metric_cards", "image", "video", "dashboard"
	);
	private static final Set<String> ALLOWED_CHART_KINDS = Set.of("line", "bar", "area", "pie", "scatter");
	private static final Set<String> ALLOWED_ALIGNMENTS = Set.of("left", "center", "right");
	private static final Set<String> ALLOWED_TRENDS = Set.of("up", "down", "neutral");
	private static final Set<String> ALLOWED_GAPS = Set.of("sm", "md", "lg");
	private static final Set<String> ALLOWED_IMAGE_MIMES = Set.of("image/png", "image/jpeg", "image/webp");
	private static final Set<String> ALLOWED_VIDEO_MIMES = Set.of("video/mp4", "video/webm");
	private static final Pattern UNSAFE_CONTENT = Pattern.compile(
		"(?i)(<\\s*script\\b|javascript\\s*:|data\\s*:\\s*text/html|on[a-z]+\\s*=)");

	private final OutputRedactor redactor;
	private final JsonMapper json;

	public ChatContentPartValidator(OutputRedactor redactor, JsonMapper json) {
		this.redactor = redactor;
		this.json = json;
	}

	public record ValidationResult(Optional<ChatContentPart> part, String warning) {
		static ValidationResult valid(ChatContentPart part) {
			return new ValidationResult(Optional.of(part), null);
		}

		static ValidationResult rejected(String warning) {
			return new ValidationResult(Optional.empty(), warning);
		}
	}

	public ValidationResult validateNode(JsonNode node, String defaultId, UUID companyId,
		UUID runId, UUID traceId, List<ToolCallTraceSummary> executedTools) {
		return validateInternal(node, defaultId, companyId, runId, traceId, executedTools, true);
	}

	public boolean exceedsMessageByteBudget(List<ChatContentPart> parts) {
		if (parts == null || parts.isEmpty()) return false;
		if (parts.size() > MAX_PARTS_PER_MESSAGE) return true;
		return json.writeValueAsString(parts).getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES;
	}

	private ValidationResult validateInternal(JsonNode node, String defaultId, UUID companyId,
		UUID runId, UUID traceId, List<ToolCallTraceSummary> executedTools, boolean allowDashboard) {
		if (node == null || !node.isObject()) {
			return ValidationResult.rejected("Part payload must be a JSON object.");
		}
		int version = node.has("version") ? node.path("version").asInt(-1) : SUPPORTED_VERSION;
		if (version != SUPPORTED_VERSION) {
			return ValidationResult.rejected("Unsupported content part version: " + version);
		}
		String type = normalizeToken(node.path("type").asString(""));
		if (!ALLOWED_TYPES.contains(type)) {
			return ValidationResult.rejected("Unsupported content part type: " + type);
		}
		if ("dashboard".equals(type) && !allowDashboard) {
			return ValidationResult.rejected("Nested dashboard containers are not allowed.");
		}
		String id = sanitizeId(node.path("id").asString(""), defaultId);
		String title = sanitizeOptionalText(node.path("title"), MAX_TITLE_CHARS);
		if (title != null && containsUnsafeContent(title)) {
			return ValidationResult.rejected("Unsafe markup rejected in part title.");
		}
		JsonNode dataNode = node.has("data") && node.get("data").isObject() ? node.get("data") : node;

		Map<String, Object> cleanData;
		try {
			cleanData = switch (type) {
				case "text" -> validateText(dataNode);
				case "table" -> validateTable(dataNode);
				case "chart" -> validateChart(dataNode);
				case "metric_cards" -> validateMetricCards(dataNode);
				case "image" -> validateMedia(dataNode, companyId, false);
				case "video" -> validateMedia(dataNode, companyId, true);
				case "dashboard" -> validateDashboard(dataNode, id, companyId, runId, traceId, executedTools);
				default -> throw new IllegalArgumentException("Unsupported part type: " + type);
			};
		} catch (IllegalArgumentException ex) {
			return ValidationResult.rejected(ex.getMessage());
		}

		ContentProvenance provenance = bindProvenance(
			node.get("provenance"), runId, traceId, executedTools);
		ChatContentPart part = new ChatContentPart(id, SUPPORTED_VERSION, type, title, cleanData, provenance);
		if (json.writeValueAsString(part).getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
			return ValidationResult.rejected("Content part exceeds maximum 128 KB size limit.");
		}
		return ValidationResult.valid(part);
	}

	private Map<String, Object> validateText(JsonNode data) {
		String raw = data.path("text").asString("");
		if (TextUtils.isBlank(raw)) {
			throw new IllegalArgumentException("Text part requires non-blank text.");
		}
		String text = sanitizeRequiredText(raw, MAX_TEXT_CHARS, "text");
		String format = normalizeToken(data.path("format").asString("markdown"));
		if (!"markdown".equals(format) && !"plain".equals(format)) {
			format = "markdown";
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("format", format);
		out.put("text", text);
		return out;
	}

	private Map<String, Object> validateTable(JsonNode data) {
		JsonNode colsNode = data.get("columns");
		JsonNode rowsNode = data.get("rows");
		if (colsNode == null || !colsNode.isArray() || colsNode.isEmpty() || colsNode.size() > MAX_TABLE_COLS) {
			throw new IllegalArgumentException("Table requires 1 to " + MAX_TABLE_COLS + " columns.");
		}
		if (rowsNode == null || !rowsNode.isArray() || rowsNode.size() > MAX_TABLE_ROWS) {
			throw new IllegalArgumentException("Table rows must be an array of at most " + MAX_TABLE_ROWS + " rows.");
		}

		List<Map<String, Object>> cols = new ArrayList<>(colsNode.size());
		List<String> colKeys = new ArrayList<>(colsNode.size());
		for (JsonNode c : colsNode) {
			if (!c.isObject()) throw new IllegalArgumentException("Table column must be an object.");
			String key = sanitizeRequiredText(c.path("key").asString(""), 80, "column.key");
			String label = sanitizeRequiredText(c.path("label").asString(key), 120, "column.label");
			String align = normalizeToken(c.path("align").asString("left"));
			if (!ALLOWED_ALIGNMENTS.contains(align)) align = "left";
			Map<String, Object> col = new LinkedHashMap<>();
			col.put("key", key);
			col.put("label", label);
			col.put("align", align);
			cols.add(col);
			colKeys.add(key);
		}

		List<Map<String, Object>> rows = new ArrayList<>(rowsNode.size());
		for (JsonNode r : rowsNode) {
			if (!r.isObject()) throw new IllegalArgumentException("Table row must be an object.");
			Map<String, Object> row = new LinkedHashMap<>();
			for (String key : colKeys) {
				row.put(key, sanitizePrimitiveCell(r.get(key)));
			}
			rows.add(row);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("columns", cols);
		out.put("rows", rows);
		return out;
	}

	private Map<String, Object> validateChart(JsonNode data) {
		String kind = normalizeToken(data.path("chartKind").asString(""));
		if (!ALLOWED_CHART_KINDS.contains(kind)) {
			throw new IllegalArgumentException("Unsupported chartKind: " + kind);
		}
		String xKey = sanitizeRequiredText(data.path("xKey").asString(""), 80, "chart.xKey");
		JsonNode seriesNode = data.get("series");
		JsonNode pointsNode = data.get("points");
		if (seriesNode == null || !seriesNode.isArray() || seriesNode.isEmpty() || seriesNode.size() > MAX_CHART_SERIES) {
			throw new IllegalArgumentException("Chart requires 1 to " + MAX_CHART_SERIES + " series.");
		}
		if (pointsNode == null || !pointsNode.isArray() || pointsNode.isEmpty() || pointsNode.size() > MAX_CHART_POINTS) {
			throw new IllegalArgumentException("Chart requires 1 to " + MAX_CHART_POINTS + " data points.");
		}

		List<Map<String, Object>> series = new ArrayList<>(seriesNode.size());
		List<String> seriesKeys = new ArrayList<>(seriesNode.size());
		for (JsonNode s : seriesNode) {
			if (!s.isObject()) throw new IllegalArgumentException("Chart series entry must be an object.");
			String key = sanitizeRequiredText(s.path("key").asString(""), 80, "series.key");
			String label = sanitizeRequiredText(s.path("label").asString(key), 120, "series.label");
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("key", key);
			entry.put("label", label);
			String color = sanitizeOptionalText(s.path("colorToken"), 40);
			if (color != null) entry.put("colorToken", color);
			series.add(entry);
			seriesKeys.add(key);
		}

		List<Map<String, Object>> points = new ArrayList<>(pointsNode.size());
		for (JsonNode p : pointsNode) {
			if (!p.isObject()) throw new IllegalArgumentException("Chart point must be an object.");
			JsonNode xVal = p.get(xKey);
			if (xVal == null || xVal.isNull() || xVal.isObject() || xVal.isArray()) {
				throw new IllegalArgumentException("Chart point missing scalar xKey: " + xKey);
			}
			Map<String, Object> point = new LinkedHashMap<>();
			point.put(xKey, sanitizeScalar(xVal));
			for (String sKey : seriesKeys) {
				JsonNode yNode = p.get(sKey);
				if (yNode == null || yNode.isNull()) {
					point.put(sKey, null);
				} else if (yNode.isNumber()) {
					double v = yNode.doubleValue();
					if (!Double.isFinite(v)) {
						throw new IllegalArgumentException("Chart values must be finite numbers.");
					}
					point.put(sKey, yNode.isIntegralNumber() ? yNode.longValue() : v);
				} else {
					throw new IllegalArgumentException("Chart series value must be numeric: " + sKey);
				}
			}
			points.add(point);
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("chartKind", kind);
		out.put("xKey", xKey);
		String yLabel = sanitizeOptionalText(data.path("yLabel"), 80);
		if (yLabel != null) out.put("yLabel", yLabel);
		out.put("series", series);
		out.put("points", points);
		return out;
	}

	private Map<String, Object> validateMetricCards(JsonNode data) {
		JsonNode cardsNode = data.get("cards");
		if (cardsNode == null || !cardsNode.isArray() || cardsNode.isEmpty() || cardsNode.size() > MAX_METRIC_CARDS) {
			throw new IllegalArgumentException("metric_cards requires 1 to " + MAX_METRIC_CARDS + " cards.");
		}
		List<Map<String, Object>> cards = new ArrayList<>(cardsNode.size());
		for (JsonNode c : cardsNode) {
			if (!c.isObject()) throw new IllegalArgumentException("Metric card must be an object.");
			String label = sanitizeRequiredText(c.path("label").asString(""), 100, "card.label");
			JsonNode valNode = c.get("value");
			if (valNode == null || valNode.isNull() || valNode.isObject() || valNode.isArray()) {
				throw new IllegalArgumentException("Metric card requires scalar value.");
			}
			Map<String, Object> card = new LinkedHashMap<>();
			card.put("label", label);
			card.put("value", sanitizeScalar(valNode));
			String formatted = sanitizeOptionalText(c.path("formattedValue"), 80);
			if (formatted != null) card.put("formattedValue", formatted);
			String delta = sanitizeOptionalText(c.path("delta"), 40);
			if (delta != null) card.put("delta", delta);
			String trend = normalizeToken(c.path("trend").asString(""));
			if (ALLOWED_TRENDS.contains(trend)) card.put("trend", trend);
			String unit = sanitizeOptionalText(c.path("unit"), 30);
			if (unit != null) card.put("unit", unit);
			cards.add(card);
		}
		return Map.of("cards", cards);
	}

	private Map<String, Object> validateMedia(JsonNode data, UUID companyId, boolean video) {
		UUID mediaId = parseUuid(data.path("mediaId").asString(""));
		if (mediaId == null) {
			throw new IllegalArgumentException("Media part requires a valid UUID mediaId.");
		}
		String expectedUrl = companyId != null
			? "/api/companies/" + companyId + "/chat/media/" + mediaId
			: "/api/chat/media/" + mediaId;
		String rawUrl = data.path("url").asString("");
		if (!rawUrl.isBlank() && !rawUrl.equals(expectedUrl)) {
			throw new IllegalArgumentException("External or cross-company media URLs are rejected.");
		}
		String mime = normalizeToken(data.path("mimeType").asString(video ? "video/mp4" : "image/png"));
		Set<String> allowedMimes = video ? ALLOWED_VIDEO_MIMES : ALLOWED_IMAGE_MIMES;
		if (!allowedMimes.contains(mime)) {
			throw new IllegalArgumentException("Unsupported media mimeType: " + mime);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("mediaId", mediaId.toString());
		out.put("url", expectedUrl);
		out.put("mimeType", mime);
		String caption = sanitizeOptionalText(data.path("caption"), MAX_TITLE_CHARS);
		if (caption != null) out.put("caption", caption);
		if (video) {
			UUID posterId = parseUuid(data.path("posterMediaId").asString(""));
			if (posterId != null) {
				out.put("posterMediaId", posterId.toString());
				out.put("posterUrl", companyId != null
					? "/api/companies/" + companyId + "/chat/media/" + posterId
					: "/api/chat/media/" + posterId);
			}
			if (data.has("durationSec") && data.get("durationSec").isNumber()) {
				double dur = data.get("durationSec").doubleValue();
				if (!Double.isFinite(dur) || dur < 0 || dur > 120) {
					throw new IllegalArgumentException("Video durationSec must be between 0 and 120.");
				}
				out.put("durationSec", dur);
			}
		} else {
			String alt = sanitizeOptionalText(data.path("alt"), MAX_TITLE_CHARS);
			if (alt != null) out.put("alt", alt);
		}
		if (data.has("width") && data.get("width").isInt() && data.get("width").asInt() > 0) {
			out.put("width", Math.min(data.get("width").asInt(), 8192));
		}
		if (data.has("height") && data.get("height").isInt() && data.get("height").asInt() > 0) {
			out.put("height", Math.min(data.get("height").asInt(), 8192));
		}
		return out;
	}

	private Map<String, Object> validateDashboard(JsonNode data, String parentId, UUID companyId,
		UUID runId, UUID traceId, List<ToolCallTraceSummary> executedTools) {
		JsonNode childrenNode = data.get("children");
		if (childrenNode == null || !childrenNode.isArray() || childrenNode.isEmpty()
			|| childrenNode.size() > MAX_DASHBOARD_CHILDREN) {
			throw new IllegalArgumentException("Dashboard requires 1 to " + MAX_DASHBOARD_CHILDREN + " child parts.");
		}
		int columns = data.has("columns") && data.get("columns").isInt()
			? Math.max(1, Math.min(data.get("columns").asInt(), 4))
			: 2;
		String gap = normalizeToken(data.path("gap").asString("md"));
		if (!ALLOWED_GAPS.contains(gap)) gap = "md";

		List<ChatContentPart> children = new ArrayList<>(childrenNode.size());
		for (int i = 0; i < childrenNode.size(); i++) {
			var res = validateInternal(childrenNode.get(i), parentId + "-child-" + i,
				companyId, runId, traceId, executedTools, false);
			if (res.part().isEmpty()) {
				throw new IllegalArgumentException("Invalid dashboard child: " + res.warning());
			}
			children.add(res.part().get());
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("columns", columns);
		out.put("gap", gap);
		out.put("children", children);
		return out;
	}

	private ContentProvenance bindProvenance(JsonNode raw, UUID runId, UUID traceId,
		List<ToolCallTraceSummary> executedTools) {
		String rawSource = raw == null ? "" : normalizeToken(raw.path("sourceType").asString("")).toUpperCase(Locale.ROOT);
		ToolKind toolKind = null;
		String accountLabel = null;
		String label = null;
		if (raw != null && raw.isObject()) {
			String tk = raw.path("toolKind").asString("");
			if (!tk.isBlank()) {
				try {
					toolKind = ToolKind.valueOf(tk.strip().toUpperCase(Locale.ROOT));
				} catch (IllegalArgumentException ignored) {}
			}
			accountLabel = sanitizeOptionalText(raw.path("accountLabel"), 160);
			label = sanitizeOptionalText(raw.path("label"), 240);
		}
		boolean matchedTool = false;
		if (toolKind != null) {
			for (ToolCallTraceSummary t : NullSafe.orEmpty(executedTools)) {
				if (t.allowed() && t.toolKind() == toolKind) {
					matchedTool = true;
					if (accountLabel == null) accountLabel = t.accountLabel();
					if (label == null) label = t.summary();
					break;
				}
			}
		}
		String effectiveSource;
		boolean verified;
		if (matchedTool) {
			effectiveSource = "TOOL_CALL";
			verified = true;
		} else if (runId != null) {
			effectiveSource = "RUN_OUTPUT";
			verified = !"TOOL_CALL".equals(rawSource) && toolKind == null;
		} else {
			effectiveSource = "MANUAL";
			verified = false;
		}
		return new ContentProvenance(effectiveSource, runId, traceId, toolKind, accountLabel, label, Instant.now(), verified);
	}

	private Object sanitizePrimitiveCell(JsonNode val) {
		if (val == null || val.isNull()) return null;
		if (val.isObject() || val.isArray()) throw new IllegalArgumentException("Table cells must be scalar values.");
		return sanitizeScalar(val, MAX_CELL_CHARS);
	}

	private Object sanitizeScalar(JsonNode val) {
		return sanitizeScalar(val, MAX_CELL_CHARS);
	}

	private Object sanitizeScalar(JsonNode val, int maxChars) {
		if (val.isBoolean()) return val.booleanValue();
		if (val.isNumber()) {
			double d = val.doubleValue();
			if (!Double.isFinite(d)) throw new IllegalArgumentException("Non-finite numbers are not allowed.");
			return val.isIntegralNumber() ? val.longValue() : d;
		}
		return sanitizeRequiredTextAllowEmpty(val.asString(""), maxChars);
	}

	private String sanitizeRequiredText(String raw, int maxChars, String field) {
		String clean = sanitizeRequiredTextAllowEmpty(raw, maxChars);
		if (clean.isBlank()) throw new IllegalArgumentException("Missing required field: " + field);
		return clean;
	}

	private String sanitizeRequiredTextAllowEmpty(String raw, int maxChars) {
		String safe = redactor.redact(NullSafe.orEmpty(raw)).replace("\u0000", "").strip();
		if (containsUnsafeContent(safe)) {
			throw new IllegalArgumentException("Unsafe HTML/script content is not allowed.");
		}
		return TextUtils.truncate(safe, maxChars);
	}

	private String sanitizeOptionalText(JsonNode node, int maxChars) {
		if (node == null || node.isNull() || node.isMissingNode()) return null;
		String raw = redactor.redact(node.asString("")).replace("\u0000", "").strip();
		if (raw.isEmpty()) return null;
		if (containsUnsafeContent(raw)) {
			throw new IllegalArgumentException("Unsafe HTML/script content is not allowed.");
		}
		return TextUtils.truncate(raw, maxChars);
	}

	private static boolean containsUnsafeContent(String value) {
		return value != null && UNSAFE_CONTENT.matcher(value).find();
	}

	private static String normalizeToken(String raw) {
		return NullSafe.orEmpty(raw).strip().toLowerCase(Locale.ROOT);
	}

	private static String sanitizeId(String raw, String fallback) {
		String clean = NullSafe.orEmpty(raw).strip().replaceAll("[^A-Za-z0-9_-]", "");
		return clean.isEmpty() ? fallback : TextUtils.truncate(clean, 64);
	}

	private static UUID parseUuid(String raw) {
		if (raw == null || raw.isBlank()) return null;
		try {
			return UUID.fromString(raw.strip());
		} catch (IllegalArgumentException ex) {
			return null;
		}
	}
}
