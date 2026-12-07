package com.shiftwork.chat;

import com.shiftwork.chat.message.ChatMentionResolver;
import com.shiftwork.domain.AgentStatus;
import com.shiftwork.domain.ChatModels.ChatParticipantAgent;
import com.shiftwork.domain.ChatModels.ChatThreadSummary;
import com.shiftwork.domain.ChatThreadKind;
import com.shiftwork.domain.Phase4HarnessModels.*;
import com.shiftwork.run.Phase4HarnessService;
import com.shiftwork.run.RunDispatchWakeupBus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Phase4EventFilterAndDispatchUnitTest {

	@Test
	void stage1SkipsCasualChatterWithZeroLlmCallsAndRoutesMentionsAndSubscribers() {
		Phase4HarnessService harness = mock(Phase4HarnessService.class);
		SemanticEventClassifier classifier = spy(new SemanticEventClassifier());
		EventFilterService filter = new EventFilterService(new ChatMentionResolver(), harness, classifier);

		UUID companyId = UUID.randomUUID();
		UUID threadId = UUID.randomUUID();
		UUID agentId = UUID.randomUUID();
		ChatParticipantAgent alice = new ChatParticipantAgent(agentId, "Alice", "alice", "Engineer", AgentStatus.ACTIVE, null, null);
		ChatThreadSummary generalThread = new ChatThreadSummary(
			threadId, companyId, ChatThreadKind.COMPANY_CHANNEL, "General",
			null, null, List.of(alice), 0L, null, Instant.now());

		// 1. Casual chatter -> Stage 1 IGNORE, zero LLM calls
		when(harness.findActiveSubscriptions(companyId, threadId, null)).thenReturn(List.of());
		var noise = filter.evaluateHumanMessage(companyId, generalThread, "thanks!", null);
		assertEquals(EventFilterStage.STAGE_1_DETERMINISTIC, noise.stage());
		assertEquals(RouterAction.IGNORE, noise.action());
		assertFalse(noise.llmInvoked());
		verifyNoInteractions(classifier);

		// 2. Explicit @mention -> Stage 1 DISPATCH_WORKER_RUN, zero LLM calls
		var mention = filter.evaluateHumanMessage(companyId, generalThread, "Hey @alice please check build", null);
		assertEquals(EventFilterStage.STAGE_1_DETERMINISTIC, mention.stage());
		assertEquals(RouterAction.DISPATCH_WORKER_RUN, mention.action());
		assertEquals(List.of(alice), mention.targetAgents());
		assertFalse(mention.llmInvoked());
		verifyNoInteractions(classifier);

		// 3. Active Thread Subscription -> Stage 1 ROUTE_TO_SUBSCRIBER fast-path, zero LLM calls
		when(harness.findActiveSubscriptions(companyId, threadId, null)).thenReturn(List.of(
			new ThreadSubscription(UUID.randomUUID(), companyId, threadId, null, agentId,
				UUID.randomUUID(), "sess-1", "sw/task-1", SubscriptionMode.ACTIVE,
				ChannelContext.CHAT_CHANNEL, null, null, Instant.now(), Instant.now())
		));
		var subOutcome = filter.evaluateHumanMessage(companyId, generalThread, "What about the tests?", null);
		assertEquals(EventFilterStage.STAGE_1_DETERMINISTIC, subOutcome.stage());
		assertEquals(RouterAction.ROUTE_TO_SUBSCRIBER, subOutcome.action());
		assertEquals(List.of(alice), subOutcome.targetAgents());
		assertFalse(subOutcome.llmInvoked());
		verifyNoInteractions(classifier);

		// 4. Ambiguous actionable message with no mention and no subscription -> Stage 2 deterministic classifier (llmInvoked=false)
		when(harness.findActiveSubscriptions(companyId, threadId, null)).thenReturn(List.of());
		var ambiguous = filter.evaluateHumanMessage(companyId, generalThread, "Can someone fix the failing build?", null);
		assertEquals(EventFilterStage.STAGE_2_SEMANTIC, ambiguous.stage());
		assertEquals(RouterAction.DISPATCH_WORKER_RUN, ambiguous.action());
		assertFalse(ambiguous.llmInvoked());
		verify(classifier, times(1)).classify(eq(generalThread), anyString(), anyList());

		// 5. Informational status query -> Stage 2 ANSWER_DIRECTLY (no worker dispatch)
		var statusQuery = filter.evaluateHumanMessage(companyId, generalThread, "What is the current status?", null);
		assertEquals(EventFilterStage.STAGE_2_SEMANTIC, statusQuery.stage());
		assertEquals(RouterAction.ANSWER_DIRECTLY, statusQuery.action());
		assertTrue(statusQuery.targetAgents().isEmpty());
		assertFalse(statusQuery.llmInvoked());
	}

	@Test
	void wakeupBusCoalescesAndDispatchesImmediately() throws InterruptedException {
		RunDispatchWakeupBus bus = new RunDispatchWakeupBus();
		CountDownLatch latch = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger(0);
		bus.registerListener(() -> {
			calls.incrementAndGet();
			latch.countDown();
		});
		bus.triggerImmediate();
		assertTrue(latch.await(2, TimeUnit.SECONDS));
		assertTrue(calls.get() >= 1);
		assertTrue(bus.wakeCount() >= 1);
	}
}
