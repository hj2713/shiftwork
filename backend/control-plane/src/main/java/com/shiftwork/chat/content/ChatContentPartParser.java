package com.shiftwork.chat.content;

import com.shiftwork.common.util.NullSafe;
import com.shiftwork.common.util.TextUtils;
import com.shiftwork.domain.ChatModels.ChatContentPart;
import com.shiftwork.domain.ChatModels.ToolCallTraceSummary;
import com.shiftwork.security.OutputRedactor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extracts ordered {@code shiftwork-part} JSON blocks from agent replies,
 * validates them via {@link ChatContentPartValidator}, and derives a readable
 * plain-text fallback {@code bodyText}.
 */
@Component
public class ChatContentPartParser {
	private static final Pattern PART_BLOCK = Pattern.compile("(?s)```shiftwork-part\\s*(\\{.*?\\})\\s*```");

	private final ChatContentPartValidator validator;
	private final OutputRedactor redactor;
	private final JsonMapper json;

	public ChatContentPartParser(ChatContentPartValidator validator, OutputRedactor redactor, JsonMapper json) {
		this.validator = validator;
		this.redactor = redactor;
		this.json = json;
	}

	public record ParsedChatContent(
		String bodyText,
		List<ChatContentPart> contentParts,
		List<String> warnings
	) {}

	public ParsedChatContent parse(String rawCleanBody, UUID companyId, UUID runId, UUID traceId,
		List<ToolCallTraceSummary> executedTools) {
		String safe = NullSafe.orEmpty(rawCleanBody);
		Matcher m = PART_BLOCK.matcher(safe);
		if (!m.find()) {
			return new ParsedChatContent(safe, List.of(), List.of());
		}

		List<ChatContentPart> parts = new ArrayList<>();
		List<String> textSegments = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		int cursor = 0;
		int partIndex = 0;
		m.reset();

		while (m.find()) {
			String before = safe.substring(cursor, m.start()).strip();
			if (!before.isEmpty()) {
				String redactedBefore = redactor.redact(before);
				textSegments.add(redactedBefore);
				addTextPartIfUnderCap(parts, warnings, partIndex++, redactedBefore);
			}
			String jsonPayload = m.group(1);
			if (parts.size() >= ChatContentPartValidator.MAX_PARTS_PER_MESSAGE) {
				warnings.add("Ignored rich part beyond max " + ChatContentPartValidator.MAX_PARTS_PER_MESSAGE + " parts.");
			} else {
				try {
					JsonNode node = json.readTree(jsonPayload);
					var res = validator.validateNode(node, "part-" + partIndex, companyId, runId, traceId, executedTools);
					if (res.part().isPresent()) {
						ChatContentPart validPart = res.part().get();
						parts.add(validPart);
						partIndex++;
					} else if (res.warning() != null) {
						warnings.add(res.warning());
					}
				} catch (RuntimeException ex) {
					warnings.add("Ignored malformed shiftwork-part JSON block.");
				}
			}
			cursor = m.end();
		}

		String tail = safe.substring(cursor).strip();
		if (!tail.isEmpty()) {
			String redactedTail = redactor.redact(tail);
			textSegments.add(redactedTail);
			addTextPartIfUnderCap(parts, warnings, partIndex, redactedTail);
		}

		boolean hasRichNonText = parts.stream().anyMatch(p -> !"text".equals(p.type()));
		if (!hasRichNonText) {
			String fallback = textSegments.isEmpty() ? "(Completed)" : String.join("\n\n", textSegments);
			return new ParsedChatContent(fallback, List.of(), List.copyOf(warnings));
		}

		while (validator.exceedsMessageByteBudget(parts) && !parts.isEmpty()) {
			parts.removeLast();
			warnings.add("Trimmed trailing content part to stay within 128 KB message limit.");
		}
		if (parts.stream().noneMatch(p -> !"text".equals(p.type()))) {
			String fallback = textSegments.isEmpty() ? "(Completed)" : String.join("\n\n", textSegments);
			return new ParsedChatContent(fallback, List.of(), List.copyOf(warnings));
		}

		String bodyText = textSegments.isEmpty()
			? buildPlainFallbackSummary(parts)
			: String.join("\n\n", textSegments);
		return new ParsedChatContent(bodyText, List.copyOf(parts), List.copyOf(warnings));
	}

	public OptionalPartResult parseSingleBlock(String jsonPayload, String defaultId, UUID companyId,
		UUID runId, UUID traceId, List<ToolCallTraceSummary> executedTools) {
		try {
			JsonNode node = json.readTree(jsonPayload);
			var res = validator.validateNode(node, defaultId, companyId, runId, traceId, executedTools);
			return new OptionalPartResult(res.part().orElse(null), res.warning());
		} catch (RuntimeException ex) {
			return new OptionalPartResult(null, "Malformed shiftwork-part JSON block.");
		}
	}

	public record OptionalPartResult(ChatContentPart part, String warning) {}

	private static void addTextPartIfUnderCap(List<ChatContentPart> parts, List<String> warnings,
		int partIndex, String text) {
		if (parts.size() >= ChatContentPartValidator.MAX_PARTS_PER_MESSAGE) {
			warnings.add("Dropped trailing text part beyond max part count.");
			return;
		}
		parts.add(new ChatContentPart(
			"part-" + partIndex,
			ChatContentPartValidator.SUPPORTED_VERSION,
			"text",
			null,
			Map.of("format", "markdown", "text", TextUtils.truncate(text, ChatContentPartValidator.MAX_TEXT_CHARS)),
			null
		));
	}

	private static String buildPlainFallbackSummary(List<ChatContentPart> parts) {
		List<String> lines = new ArrayList<>();
		for (ChatContentPart p : parts) {
			if (!TextUtils.isBlank(p.title())) {
				lines.add("[" + p.type() + "] " + p.title());
			} else {
				lines.add("[" + p.type() + "]");
			}
		}
		return String.join("\n", lines);
	}
}
