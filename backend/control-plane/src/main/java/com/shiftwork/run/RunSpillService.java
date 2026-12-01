package com.shiftwork.run;

import com.shiftwork.api.ApiException;
import com.shiftwork.auth.AuthenticatedUser;
import com.shiftwork.database.repository.RunSpillRepository;
import com.shiftwork.domain.AcpModels.RunSpillPage;
import com.shiftwork.domain.AcpModels.RunSpillSummary;
import com.shiftwork.domain.AcpModels.SpillStreamKind;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.storage.StorageService;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Offloads large run/tool outputs (>4 KB default cap) to durable storage with redaction and paged/grep reads.
 */
@Service
public class RunSpillService {
	public static final int DEFAULT_INLINE_CAP_BYTES = 4096;
	public static final int MAX_PREVIEW_BYTES = 2048;
	public static final int DEFAULT_PAGE_LINES = 200;
	public static final int MAX_PAGE_LINES = 500;
	public static final int DEFAULT_PAGE_BYTES = 16384;
	public static final int MAX_PAGE_BYTES = 65536;
	private static final Duration DEFAULT_RETENTION = Duration.ofDays(30);

	private final RunSpillRepository repo;
	private final StorageService storage;
	private final OutputRedactor redactor;
	private final RunService runs;

	public record SpillOutcome(boolean spilled, String inlineText, RunSpillSummary summary) {}

	public RunSpillService(RunSpillRepository repo, StorageService storage, OutputRedactor redactor, RunService runs) {
		this.repo = repo;
		this.storage = storage;
		this.redactor = redactor;
		this.runs = runs;
	}

	@Transactional
	public SpillOutcome spillIfNeeded(UUID companyId, UUID runId, String streamKind, String rawText,
		String stepId, String toolName) {
		return spillIfNeeded(companyId, runId, streamKind, rawText, stepId, toolName, DEFAULT_INLINE_CAP_BYTES);
	}

	@Transactional
	public SpillOutcome spillIfNeeded(UUID companyId, UUID runId, String streamKind, String rawText,
		String stepId, String toolName, int inlineCapBytes) {
		String safeText = rawText == null ? "" : sanitizeText(redactor.redact(rawText));
		byte[] utf8 = safeText.getBytes(StandardCharsets.UTF_8);
		int cap = inlineCapBytes <= 0 ? DEFAULT_INLINE_CAP_BYTES : inlineCapBytes;
		if (utf8.length <= cap) {
			return new SpillOutcome(false, safeText, null);
		}
		var summary = persistRedactedSpill(companyId, runId, streamKind, safeText, utf8, stepId, toolName);
		return new SpillOutcome(true, summary.previewText(), summary);
	}

	@Transactional
	public RunSpillSummary createSpill(UUID companyId, UUID runId, String streamKind, String rawContent,
		String stepId, String toolName) {
		String safeText = rawContent == null ? "" : sanitizeText(redactor.redact(rawContent));
		byte[] utf8 = safeText.getBytes(StandardCharsets.UTF_8);
		return persistRedactedSpill(companyId, runId, streamKind, safeText, utf8, stepId, toolName);
	}

	@Transactional
	public RunSpillSummary createSpillFromStream(UUID companyId, UUID runId, String streamKind,
		InputStream rawStream, String stepId, String toolName) {
		Objects.requireNonNull(companyId, "companyId");
		Objects.requireNonNull(runId, "runId");
		String normalizedStream = normalizeStreamKind(streamKind);
		UUID spillId = UUID.randomUUID();
		String storageKey = "spills/" + companyId + "/" + runId + "/" + spillId + ".log";
		long maxAllowedBytes = 128L * 1024L * 1024L;
		Path temp = null;
		try {
			temp = Files.createTempFile("shiftwork-spill-", ".log");
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			long totalBytes = 0;
			int lines = 0;
			StringBuilder head = new StringBuilder();
			java.util.ArrayDeque<String> tailLines = new java.util.ArrayDeque<>(16);
			try (var reader = new BufferedReader(new InputStreamReader(new BufferedInputStream(rawStream), StandardCharsets.UTF_8));
			     var out = new BufferedOutputStream(new DigestOutputStream(Files.newOutputStream(temp), md));
			     var writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
				String line;
				while ((line = reader.readLine()) != null) {
					String clean = sanitizeText(redactor.redact(line));
					byte[] lineBytes = (clean + "\n").getBytes(StandardCharsets.UTF_8);
					totalBytes += lineBytes.length;
					if (totalBytes > maxAllowedBytes) {
						throw invalidInput("Spill stream exceeds 128 MB maximum size");
					}
					writer.write(clean);
					writer.write('\n');
					lines++;
					if (head.length() < 900) {
						head.append(clean).append('\n');
					}
					if (tailLines.size() >= 10) {
						tailLines.removeFirst();
					}
					tailLines.addLast(clean);
				}
				writer.flush();
			}
			try (var in = Files.newInputStream(temp)) {
				storage.put(storageKey, in);
			}
			String sha256 = HexFormat.of().formatHex(md.digest());
			String preview = totalBytes <= MAX_PREVIEW_BYTES
				? head.toString()
				: safeHead(head.toString(), 768) + "\n... [spilled " + totalBytes + " bytes / " + lines + " lines] ...\n"
					+ safeTail(String.join("\n", tailLines), 768);
			Instant expiresAt = Instant.now().plus(DEFAULT_RETENTION);
			return repo.insert(spillId, companyId, runId, normalizedStream, storageKey, totalBytes, lines,
				sha256, preview, trimNullable(stepId, 160), trimNullable(redactor.redact(toolName), 160), expiresAt)
				.toSummary();
		} catch (IOException ex) {
			throw new UncheckedIOException("Failed to stream spill output", ex);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		} finally {
			if (temp != null) {
				try {
					Files.deleteIfExists(temp);
				} catch (IOException ignored) {}
			}
		}
	}

	private RunSpillSummary persistRedactedSpill(UUID companyId, UUID runId, String streamKind, String safeText,
		byte[] utf8, String stepId, String toolName) {
		Objects.requireNonNull(companyId, "companyId");
		Objects.requireNonNull(runId, "runId");
		String normalizedStream = normalizeStreamKind(streamKind);
		UUID spillId = UUID.randomUUID();
		String storageKey = "spills/" + companyId + "/" + runId + "/" + spillId + ".log";
		storage.put(storageKey, new ByteArrayInputStream(utf8));
		int lines = countLines(safeText);
		String sha256 = sha256Hex(utf8);
		String preview = buildPreview(safeText, lines, utf8.length);
		Instant expiresAt = Instant.now().plus(DEFAULT_RETENTION);
		return repo.insert(spillId, companyId, runId, normalizedStream, storageKey, utf8.length, lines,
			sha256, preview, trimNullable(stepId, 160), trimNullable(redactor.redact(toolName), 160), expiresAt)
			.toSummary();
	}

	public List<RunSpillSummary> listSpills(AuthenticatedUser user, UUID companyId, UUID runId) {
		var run = runs.get(user, companyId, runId);
		return repo.listByRun(run.companyId(), run.id());
	}

	public List<RunSpillSummary> listByCompanyRun(UUID companyId, UUID runId) {
		return repo.listByRun(companyId, runId);
	}

	public RunSpillPage readSpillPage(AuthenticatedUser user, UUID companyId, UUID runId, UUID spillId,
		String cursor, Integer startLine, Integer limit, String grep, Long byteOffset, Integer maxBytes) {
		var run = runs.get(user, companyId, runId);
		return readSpillPageDirect(run.companyId(), run.id(), spillId, cursor, startLine, limit, grep, byteOffset, maxBytes);
	}

	public RunSpillPage readSpillPageDirect(UUID companyId, UUID runId, UUID spillId,
		String cursor, Integer startLine, Integer limit, String grep, Long byteOffset, Integer maxBytes) {
		var record = repo.findById(companyId, runId, spillId).orElseThrow(ApiException::notFound);
		if (record.expiresAt() != null && !Instant.now().isBefore(record.expiresAt())) {
			throw expired();
		}
		if (!storage.exists(record.storageKey())) {
			throw expired();
		}
		if (byteOffset != null) {
			return readBytes(record, byteOffset, maxBytes);
		}
		int effectiveStart = parseStartLine(cursor, startLine);
		int effectiveLimit = limit == null ? DEFAULT_PAGE_LINES : clamp(limit, 1, MAX_PAGE_LINES);
		Pattern pattern = compileGrep(grep);
		var slice = storage.readLineRange(record.storageKey(), effectiveStart, effectiveLimit, pattern)
			.orElseThrow(ApiException::notFound);
		String nextCursor = slice.hasMore() ? Long.toString(slice.endLine() + 1L) : null;
		String content = String.join("\n", slice.lines());
		List<String> matches = pattern != null ? slice.lines() : List.of();
		return new RunSpillPage(
			record.id(),
			record.runId(),
			record.companyId(),
			record.streamKind(),
			record.byteSize(),
			record.lineCount(),
			record.sha256(),
			"utf-8",
			slice.startLine(),
			slice.endLine(),
			nextCursor,
			slice.hasMore(),
			content,
			matches
		);
	}

	private RunSpillPage readBytes(RunSpillRepository.SpillRecord record, long byteOffset, Integer maxBytes) {
		if (byteOffset < 0) {
			throw invalidInput("byteOffset must be >= 0");
		}
		int cappedBytes = maxBytes == null ? DEFAULT_PAGE_BYTES : clamp(maxBytes, 1, MAX_PAGE_BYTES);
		var slice = storage.readByteRange(record.storageKey(), byteOffset, cappedBytes).orElseThrow(ApiException::notFound);
		String nextCursor = slice.hasMore() ? Long.toString(slice.endByte()) : null;
		return new RunSpillPage(
			record.id(),
			record.runId(),
			record.companyId(),
			record.streamKind(),
			record.byteSize(),
			record.lineCount(),
			record.sha256(),
			"utf-8",
			slice.startByte(),
			slice.endByte(),
			nextCursor,
			slice.hasMore(),
			new String(slice.bytes(), StandardCharsets.UTF_8),
			List.of()
		);
	}

	private static int parseStartLine(String cursor, Integer startLine) {
		if (cursor != null && !cursor.isBlank()) {
			String trimmed = cursor.strip();
			if (!trimmed.matches("[0-9]{1,9}")) {
				throw invalidInput("Invalid spill cursor");
			}
			int parsed = Integer.parseInt(trimmed);
			if (parsed < 1) {
				throw invalidInput("Spill cursor must be >= 1");
			}
			return parsed;
		}
		if (startLine != null) {
			if (startLine < 1) {
				throw invalidInput("startLine must be >= 1");
			}
			return startLine;
		}
		return 1;
	}

	private static Pattern compileGrep(String grep) {
		if (grep == null || grep.isEmpty()) {
			return null;
		}
		if (grep.length() > 512) {
			throw invalidInput("Grep pattern exceeds 512 characters");
		}
		try {
			return Pattern.compile(grep);
		} catch (PatternSyntaxException ex) {
			throw invalidInput("Invalid grep regex: " + ex.getDescription());
		}
	}

	private static String normalizeStreamKind(String raw) {
		if (raw == null || raw.isBlank()) {
			return SpillStreamKind.tool_output.name();
		}
		String lower = raw.strip().toLowerCase();
		for (var kind : SpillStreamKind.values()) {
			if (kind.name().equals(lower)) {
				return kind.name();
			}
		}
		throw invalidInput("Unsupported spill streamKind: " + raw);
	}

	private static int countLines(String text) {
		if (text == null || text.isEmpty()) {
			return 0;
		}
		int lines = 1;
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == '\n') {
				lines++;
			}
		}
		return lines;
	}

	private static String buildPreview(String safeText, int lines, int totalBytes) {
		if (safeText == null || safeText.isEmpty()) {
			return "";
		}
		if (safeText.length() <= MAX_PREVIEW_BYTES) {
			return safeText;
		}
		int edge = 768;
		String head = safeHead(safeText, edge);
		String tail = safeTail(safeText, edge);
		return head + "\n... [spilled " + totalBytes + " bytes / " + lines + " lines] ...\n" + tail;
	}

	private static String safeHead(String text, int maxLen) {
		if (text == null || text.length() <= maxLen) return text == null ? "" : text;
		int end = maxLen;
		if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(0, end);
	}

	private static String safeTail(String text, int maxLen) {
		if (text == null || text.length() <= maxLen) return text == null ? "" : text;
		int start = text.length() - maxLen;
		if (start < text.length() && Character.isLowSurrogate(text.charAt(start))) {
			start++;
		}
		return text.substring(start);
	}

	private static String sha256Hex(byte[] bytes) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(md.digest(bytes));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	private static String sanitizeText(String text) {
		return text.replace("\u0000", "");
	}

	private static String trimNullable(String value, int maxLen) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String trimmed = value.strip().replace("\u0000", "");
		return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static ApiException invalidInput(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", message);
	}

	private static ApiException expired() {
		return new ApiException(HttpStatus.GONE, "SPILL_EXPIRED", "Spill content has expired or is no longer available");
	}
}
