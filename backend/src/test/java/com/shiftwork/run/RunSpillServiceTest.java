package com.shiftwork.run;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shiftwork.api.ApiException;
import com.shiftwork.config.ShiftworkProperties;
import com.shiftwork.database.repository.RunSpillRepository;
import com.shiftwork.database.repository.RunSpillRepository.SpillRecord;
import com.shiftwork.security.OutputRedactor;
import com.shiftwork.storage.LocalDiskStorageService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

class RunSpillServiceTest {

	@Test
	void offloadsOver10MbOutputRedactsSecretsSlicesMiddleTailAndGreps(@TempDir Path storageDir) {
		var props = new ShiftworkProperties(storageDir.toString());
		var storage = new LocalDiskStorageService(props);
		var redactor = new OutputRedactor();
		RunService runService = mock(RunService.class);

		Map<UUID, SpillRecord> store = new ConcurrentHashMap<>();
		RunSpillRepository repo = mock(RunSpillRepository.class);
		when(repo.insert(any(), any(), any(), any(), any(), anyLong(), anyInt(), any(), any(), any(), any(), any()))
			.thenAnswer(inv -> {
				SpillRecord rec = new SpillRecord(
					inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3),
					inv.getArgument(4), inv.getArgument(5), inv.getArgument(6), inv.getArgument(7),
					inv.getArgument(8), inv.getArgument(9), inv.getArgument(10), Instant.now(), inv.getArgument(11)
				);
				store.put(rec.id(), rec);
				return rec;
			});
		when(repo.findById(any(), any(), any())).thenAnswer(inv -> {
			SpillRecord r = store.get(inv.getArgument(2));
			if (r != null && r.companyId().equals(inv.getArgument(0)) && r.runId().equals(inv.getArgument(1))) {
				return Optional.of(r);
			}
			return Optional.empty();
		});

		var service = new RunSpillService(repo, storage, redactor, runService);
		UUID companyId = UUID.randomUUID();
		UUID runId = UUID.randomUUID();

		StringBuilder big = new StringBuilder(11 * 1024 * 1024);
		for (int i = 1; i <= 175_000; i++) {
			if (i == 75_000) {
				big.append("line-75000 ERROR sk-abcdefghijklmnopqrstuvwxyz123456\n");
			} else {
				big.append("line-").append(i).append(" ok payload padding 0123456789abcdef0123456789abcdef\n");
			}
		}

		var outcome = service.spillIfNeeded(companyId, runId, "stdout", big.toString(), "step-1", "pytest");
		assertTrue(outcome.spilled());
		assertNotNull(outcome.summary());
		assertTrue(outcome.summary().byteSize() > 10 * 1024 * 1024);
		assertTrue(outcome.summary().previewText().length() <= 2200);

		UUID spillId = outcome.summary().spillId();
		var middle = service.readSpillPageDirect(companyId, runId, spillId, null, 74999, 3, null, null, null);
		assertEquals(74999, middle.startOffset());
		assertEquals(75001, middle.endOffset());
		assertTrue(middle.hasMore());
		assertFalse(middle.content().contains("sk-abcdefghijklmnopqrstuvwxyz123456"));
		assertTrue(middle.content().contains("[REDACTED_SECRET]"));

		var grepped = service.readSpillPageDirect(companyId, runId, spillId, null, 1, 20, "ERROR", null, null);
		assertEquals(1, grepped.matches().size());
		assertTrue(grepped.matches().getFirst().startsWith("L75000: "));

		var badRegex = assertThrows(ApiException.class,
			() -> service.readSpillPageDirect(companyId, runId, spillId, null, 1, 10, "[unclosed", null, null));
		assertEquals(HttpStatus.BAD_REQUEST, badRegex.status());

		// Expired spill returns 410 SPILL_EXPIRED
		UUID expiredId = UUID.randomUUID();
		store.put(expiredId, new SpillRecord(
			expiredId, companyId, runId, "stdout", "spills/expired.log", 100, 1, "abc",
			"preview", null, null, Instant.now().minusSeconds(60), Instant.now().minusSeconds(10)
		));
		var gone = assertThrows(ApiException.class,
			() -> service.readSpillPageDirect(companyId, runId, expiredId, null, 1, 10, null, null, null));
		assertEquals(HttpStatus.GONE, gone.status());
		assertEquals("SPILL_EXPIRED", gone.code());

		// Streaming >16 MB ingest (B-10) + surrogate-safe preview + single-line byte truncation
		String hugeLine = "ERR_" + "Z".repeat(25_000) + "\uD83D\uDE80" + "\n";
		byte[] streamBytes = (hugeLine + "line-2\n".repeat(450_000)).getBytes(StandardCharsets.UTF_8);
		var streamed = service.createSpillFromStream(companyId, runId, "combined",
			new ByteArrayInputStream(streamBytes), "step-stream", "test-stream");
		assertTrue(streamed.byteSize() > 3_000_000L);
		var grepTruncated = service.readSpillPageDirect(companyId, runId, streamed.spillId(), null, 1, 10, "ERR_", null, null);
		assertEquals(1, grepTruncated.matches().size());
		assertTrue(grepTruncated.matches().getFirst().contains("[line truncated; use byteOffset paging]"));
		assertTrue(grepTruncated.matches().getFirst().length() < 20_000);
	}
}
