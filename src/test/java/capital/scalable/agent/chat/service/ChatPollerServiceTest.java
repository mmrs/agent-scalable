package capital.scalable.agent.chat.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.client.TelegramTestFailures;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.service.ChatProviderRegistryService.Provider;
import capital.scalable.agent.chat.repository.MongoChatProviderRepository;
import capital.scalable.agent.chat.repository.ChatProviderRepository;
import capital.scalable.agent.chat.repository.ChatStateDocumentRepository;
import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.chat.repository.DiscardingChatAuditRepository;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.chat.repository.ChatConversationRepository;
import capital.scalable.agent.chat.repository.ChatOffsetDocumentRepository;
import capital.scalable.agent.chat.repository.MongoChatConversationRepository;
import capital.scalable.agent.chat.repository.MongoChatOffsetRepository;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What the chat bridge does with a question, and what it refuses to do with one.
 *
 * <p>The properties under test are the ones whose failure is silent: an unauthorised chat that gets
 * answered, a question answered twice because the offset rewound, a batch that stalls forever
 * because one update was malformed, and a reply lost entirely because its markup was refused.
 *
 * <p>None of these announces itself — each looks like the bot working, or like the bot being quiet.
 */
class ChatPollerServiceTest {
	private static final String DATABASE = "agent_chat_poller_test";

	private static MongoTestSupport.Handle mongo;

	private static ChatOffsetRepository offsets;

	private static ChatConversationRepository conversations;

	private static ChatProviderRepository selections;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		offsets = new MongoChatOffsetRepository(
				mongo.repository(ChatOffsetDocumentRepository.class));
		conversations = new MongoChatConversationRepository(
				mongo.repository(ChatStateDocumentRepository.class));
		selections = new MongoChatProviderRepository(
				mongo.repository(ChatStateDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
		// Seeded to zero: the retired in-memory double never read empty, and an empty store sends
		// the poller down the backlog-resync path these tests are not about.
		offsets.write(0);
	}


	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"),
			ZoneOffset.UTC);

	private static final String ALLOWED = "4242";

	/** Records what was sent instead of reaching Telegram. */
	private static final class RecordingTelegram extends TelegramClient {

		final List<String> sent = new ArrayList<>();

		final List<String> parseModes = new ArrayList<>();

		final List<Long> deleted = new ArrayList<>();

		List<TelegramClient.Update> queued = List.of();

		RuntimeException failFirstSendWith;

		private long nextId = 100;

		RecordingTelegram() {
			super("test-token", Duration.ofSeconds(1));
		}

		@Override
		public List<Long> send(String chatId, String text, String parseMode) {
			if (this.failFirstSendWith != null) {
				RuntimeException failure = this.failFirstSendWith;
				this.failFirstSendWith = null;
				throw failure;
			}
			this.sent.add(text);
			this.parseModes.add(parseMode);
			return List.of(this.nextId++);
		}

		@Override
		public void deleteMessage(String chatId, long messageId) {
			this.deleted.add(messageId);
		}

		/**
		 * Honours the offset the way Telegram does.
		 *
		 * <p>Returning the queue regardless would make every offset test pass against a stub that
		 * cannot forget anything, which is the opposite of what the offset is for. A negative
		 * offset asks for whatever is still held, which is how a resync inspects the backlog.
		 */
		@Override
		public List<TelegramClient.Update> getUpdates(long offset) {
			return offset < 0 ? this.queued
					: this.queued.stream().filter(u -> u.updateId() >= offset).toList();
		}
	}

	private static ChatProperties properties(boolean html, Duration expiry) {
		return properties(html, expiry, Duration.ofHours(8));
	}

	private static ChatProperties properties(boolean html, Duration expiry, Duration window) {
		return new ChatProperties(true, "claude",
				Map.of("claude", new ChatProperties.ProviderProperties("claude", "claude",
						"claude-haiku-4-5-20251001", List.of(), List.of(), List.of())), true,
				html ? "html" : "plain", true, Duration.ofMinutes(5), expiry, false,
				Duration.ofDays(30), Duration.ofSeconds(1),
				Duration.ofSeconds(1), window,
				Duration.ofSeconds(1), Duration.ofSeconds(1),
				Duration.ofMinutes(5),
				"test-token", ALLOWED,
				"playbooks",
				new ChatProperties.DatabaseProperties(""));
	}

	/** One provider, "claude", answering with the backend given — the shape every older test assumed. */
	private static ChatProviderRegistryService registry(AnswerBackendService backend) {
		return new ChatProviderRegistryService("claude", Map.of("claude", new Provider("claude",
				"claude", "claude-haiku-4-5-20251001", backend, () -> { })));
	}

	private static ChatAuditService silentAudit() {
		return new ChatAuditService(new DiscardingChatAuditRepository(), false, true, CLOCK);
	}

	private static ChatPollerService poller(RecordingTelegram telegram, AnswerBackendService backend,
			ChatOffsetRepository offsets, ChatProperties properties) {
		return new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED), registry(backend), offsets, conversations, selections, silentAudit(),
				new ReplyExpiryService(telegram, properties.expireRepliesAfter(), CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK);
	}

	@Test
	@DisplayName("a refused tool is named in the reply and on the audit record")
	void refusedToolIsNamedInReplyAndAudit() {
		List<ChatAuditEntity> written = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		AnswerBackendService refusing = (question, resume) -> new AnswerBackendService.Answer(
				"UNAVAILABLE", AnswerBackendService.Usage.NONE, null, false, List.of("WebSearch", "mcp__scalable__ingest_refresh"));

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry(refusing), offsets, conversations, selections,
				new ChatAuditService(written::add, true, true, CLOCK),
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, "what day is it?"));

		// The reply says which tool, so a complete-looking answer is never read as one.
		assertThat(telegram.sent.get(0)).contains("Could not use WebSearch, mcp__scalable__ingest_refresh");
		assertThat(written.getLast().refusals()).containsExactly("WebSearch", "mcp__scalable__ingest_refresh");
		assertThat(written.getLast().degraded()).as("a refusal is not lost continuity").isFalse();
	}

	@Test
	@DisplayName("a clean answer is delivered exactly as produced")
	void cleanAnswerIsUntouched() {
		RecordingTelegram telegram = new RecordingTelegram();

		poller(telegram, answering("All quiet."), offsets, properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(telegram.sent.get(0)).doesNotContain("Could not use");
	}

	@Test
	@DisplayName("a backend that cannot resume is never handed a stored conversation")
	void nonResumingBackendAnswersFresh() {
		// The window is declared inactive rather than applied: a pointer the backend cannot
		// understand must not reach it, however fresh the stored conversation is.
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation("sess-old",
				CLOCK.instant(), false, "claude"));
		List<String> resumedWith = new ArrayList<>();
		AnswerBackendService nonResuming = new AnswerBackendService() {

			@Override
			public Capabilities capabilities() {
				return new Capabilities(false, false, RefusalSignal.ENVELOPE);
			}

			@Override
			public Answer answer(String question, String resumeId) {
				resumedWith.add(resumeId);
				return new Answer("fresh", Usage.NONE, null, false);
			}
		};
		RecordingTelegram telegram = new RecordingTelegram();

		poller(telegram, nonResuming, offsets, properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "and the second one?"));

		assertThat(resumedWith).containsExactly((String) null);
		assertThat(telegram.sent.get(0)).contains("fresh");
	}

	private static AnswerBackendService answering(String text) {
		return (question, resume) -> new AnswerBackendService.Answer(text, AnswerBackendService.Usage.NONE, null, false);
	}

	@Test
	@DisplayName("the question is recorded before the answer is asked for, not after it arrives")
	void questionIsRecordedOnReceipt() {
		// An answer can take minutes. Recording only on completion meant a process that died in
		// that window left no trace of the question at all — the exchange most worth having.
		List<ChatAuditEntity> written = new java.util.ArrayList<>();
		ChatAuditService audit = new ChatAuditService(written::add, true, true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();

		AnswerBackendService slow = (question, resume) -> {
			// Mid-answer: the receipt must already be stored, and it must carry the question.
			assertThat(written).hasSize(1);
			assertThat(written.getFirst().question()).isEqualTo("status?");
			assertThat(written.getFirst().answer()).isNull();
			return new AnswerBackendService.Answer("All quiet.", AnswerBackendService.Usage.NONE, null, false);
		};

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry(slow), offsets, conversations, selections, audit,
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		// Two records, one exchange: the receipt, then what came back.
		assertThat(written).hasSize(2);
		assertThat(written.getFirst().exchangeId()).isEqualTo(written.getLast().exchangeId());
		// What was sent, header and all — the audit records the message, not the raw answer.
		assertThat(written.getLast().answer()).contains("All quiet.").contains("READ-ONLY");
		// Two records on the happy path: a failed send would append a third.
		assertThat(written.getLast().error()).isNull();
	}

	@Test
	@DisplayName("a reply that never arrives is recorded as such, beside the answer that was written")
	void failedDeliveryIsRecorded() {
		// The answer is stored before the send, so without this the transcript would show a reply
		// the user never received and read as though it had arrived.
		List<ChatAuditEntity> written = new java.util.ArrayList<>();
		ChatAuditService audit = new ChatAuditService(written::add, true, true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.failFirstSendWith = new IllegalStateException("telegram unreachable");

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry(answering("All quiet.")), offsets, conversations, selections, audit,
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		// Receipt, answer, and the failure — one exchange throughout.
		assertThat(written).hasSize(3);
		assertThat(written).extracting(ChatAuditEntity::exchangeId).containsOnly(
				written.getFirst().exchangeId());
		assertThat(written.get(1).error()).as("the answer itself was produced").isNull();
		assertThat(written.getLast().error()).contains("telegram unreachable");
		assertThat(written.getLast().answer()).contains("All quiet.");
	}

	@Test
	@DisplayName("a message from another chat is never answered")
	void unauthorisedChatIsNotAnswered() {
		RecordingTelegram telegram = new RecordingTelegram();
		AtomicInteger asked = new AtomicInteger();
		AnswerBackendService backend = (question, resume) -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("secret", AnswerBackendService.Usage.NONE, null, false);
		};
		ChatPollerService poller = poller(telegram, backend, offsets,
				properties(true, Duration.ZERO));

		boolean delivered = poller.handle(new TelegramClient.Update(1, "9999", "how am I doing?"));

		assertThat(delivered).isFalse();
		assertThat(telegram.sent).as("nothing may be sent to an unconfigured chat").isEmpty();
		assertThat(asked).as("the model must not even be asked; the answer would exist").hasValue(0);
	}

	@Test
	@DisplayName("the reply carries the checked session mode, not an assumed one")
	void replyCarriesTheHeader() {
		RecordingTelegram telegram = new RecordingTelegram();
		ChatPollerService poller = poller(telegram, answering("All quiet."),
				offsets, properties(true, Duration.ZERO));

		poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(telegram.sent).hasSize(1);
		assertThat(telegram.sent.get(0))
				.contains("READ-ONLY")
				.contains("MONITOR")
				.contains("Haiku 4.5")
				.endsWith("All quiet.");
	}

	@Test
	@DisplayName("a failed session check reports UNKNOWN rather than the reassuring answer")
	void failedModeCheckSaysUnknown() {
		RecordingTelegram telegram = new RecordingTelegram();
		ChatProperties properties = properties(true, Duration.ZERO);
		ChatPollerService poller = new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED), registry(answering("All quiet.")), offsets, conversations, selections, silentAudit(),
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> {
					throw new IllegalStateException("broker unreachable");
				}, false, CLOCK);

		poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(telegram.sent.get(0)).contains("UNKNOWN").doesNotContain("READ-ONLY");
	}

	@Test
	@DisplayName("a backend failure still produces a reply")
	void backendFailureStillReplies() {
		RecordingTelegram telegram = new RecordingTelegram();
		AnswerBackendService broken = (question, resume) -> {
			throw new BackendException("the model took longer than 120s");
		};
		ChatPollerService poller = poller(telegram, broken, offsets,
				properties(true, Duration.ZERO));

		assertThat(poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"))).isTrue();
		assertThat(telegram.sent.get(0)).contains("Couldn't answer that")
				.contains("the model took longer than 120s");
	}

	@Test
	@DisplayName("refused markup costs the formatting, not the answer")
	void refusedHtmlIsRetriedAsPlainText() {
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.failFirstSendWith = new TelegramClient.TelegramException(
				"sendMessage failed: can't parse entities", 400);
		ChatPollerService poller = poller(telegram, answering("**SELL** Alphabet"),
				offsets, properties(true, Duration.ZERO));

		assertThat(poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"))).isTrue();
		assertThat(telegram.parseModes).containsExactly("");
		assertThat(telegram.sent.get(0)).contains("SELL Alphabet").doesNotContain("<b>");
	}

	@Test
	@DisplayName("a partial send is retried from where it stopped, not from the beginning")
	void partialSendResumes() {
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.failFirstSendWith = TelegramTestFailures
				.partialSend("sendMessage failed: can't parse entities", 400, List.of(7L),
						"the unsent rest");
		ChatPollerService poller = poller(telegram, answering("first half\nthe unsent rest"),
				offsets, properties(true, Duration.ZERO));

		poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(telegram.sent).hasSize(1);
		assertThat(telegram.sent.get(0))
				.as("only the part that never arrived may be resent")
				.isEqualTo("the unsent rest");
	}

	@Test
	@DisplayName("one malformed update does not stall the queue behind it")
	void oneBadUpdateDoesNotStallTheQueue() {
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.queued = List.of(
				new TelegramClient.Update(10, ALLOWED, "first"),
				new TelegramClient.Update(11, ALLOWED, "second"));
		AtomicInteger calls = new AtomicInteger();
		AnswerBackendService explodingOnce = (question, resume) -> {
			if (calls.getAndIncrement() == 0) {
				throw new IllegalStateException("something unexpected");
			}
			return new AnswerBackendService.Answer("fine", AnswerBackendService.Usage.NONE, null, false);
		};
		ChatPollerService poller = poller(telegram, explodingOnce, offsets,
				properties(true, Duration.ZERO));

		long next = poller.pollOnce(0);

		assertThat(next).as("the offset must advance past the failure").isEqualTo(12);
		assertThat(calls).hasValue(2);
	}

	@Test
	@DisplayName("an unreadable stored offset skips the backlog instead of replaying it")
	void unreadableOffsetSkipsTheBacklog() {
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.queued = List.of(
				new TelegramClient.Update(500, ALLOWED, "old"),
				new TelegramClient.Update(501, ALLOWED, "older"));
		List<Long> written = new ArrayList<>();
		ChatOffsetRepository unreadable = mock(ChatOffsetRepository.class);
		when(unreadable.read()).thenReturn(Optional.empty());
		doAnswer(invocation -> written.add(invocation.getArgument(0)))
				.when(unreadable).write(anyLong());
		AtomicInteger asked = new AtomicInteger();
		AnswerBackendService counting = (question, resume) -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("hi", AnswerBackendService.Usage.NONE, null, false);
		};

		ChatPollerService poller = poller(telegram, counting, unreadable, properties(true, Duration.ZERO));
		poller.runCycle();

		assertThat(written).as("the skipped position is persisted immediately").contains(502L);
		assertThat(asked).as("a backlog of old questions must not be answered")
				.hasValue(0);
	}

	@Test
	@DisplayName("the offset is persisted once the batch is handled")
	void offsetIsPersisted() {
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.queued = List.of(new TelegramClient.Update(77, ALLOWED, "hello"));

		poller(telegram, answering("hi"), offsets, properties(true, Duration.ZERO)).runCycle();

		assertThat(offsets.read()).contains(78L);
	}

	@Test
	@DisplayName("a store blip after an answer never re-answers the question")
	void failedOffsetWriteDoesNotReanswer() {
		// Persist-before-advance meant a Mongo blip here re-fetched the same update next cycle:
		// a fresh model call and a duplicate reply on every supervisor backoff until the store
		// recovered. The process's own memory is the authority; the store is for the NEXT one.
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.queued = List.of(new TelegramClient.Update(77, ALLOWED, "hello"));
		List<Long> written = new ArrayList<>();
		ChatOffsetRepository blipping = mock(ChatOffsetRepository.class);
		when(blipping.read()).thenReturn(Optional.of(0L));
		// Consecutive stubbing is the whole double: the first write blips, the retry lands.
		doThrow(new StoreUnavailableException("store blip", new RuntimeException()))
				.doAnswer(invocation -> written.add(invocation.getArgument(0)))
				.when(blipping).write(anyLong());
		AtomicInteger asked = new AtomicInteger();
		AnswerBackendService counting = (question, resume) -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("hi", AnswerBackendService.Usage.NONE, null, false);
		};
		ChatPollerService poller = poller(telegram, counting, blipping, properties(true, Duration.ZERO));

		try {
			poller.runCycle();
		}
		catch (RuntimeException expected) {
			// The supervisor sees the failure and backs off; that part is unchanged.
		}
		poller.runCycle();

		assertThat(asked).as("the answered question must not be answered again").hasValue(1);
		assertThat(written).as("the persist is retried once the store recovers").contains(78L);
	}

	@Test
	@DisplayName("a reply is deleted once its window is up, and not before")
	void expiredRepliesAreDeleted() {
		RecordingTelegram telegram = new RecordingTelegram();
		MovableClock clock = new MovableClock(CLOCK.instant());
		ChatProperties properties = properties(true, Duration.ofHours(2));
		ReplyExpiryService expiry = new ReplyExpiryService(telegram, Duration.ofHours(2), clock);
		ChatPollerService poller = new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED), registry(answering("All quiet.")), offsets, conversations, selections, silentAudit(), expiry,
				() -> SessionMode.READ_ONLY, false, clock);

		poller.handle(new TelegramClient.Update(1, ALLOWED, "status?"));
		assertThat(expiry.pendingCount()).isEqualTo(1);

		expiry.sweep();
		assertThat(telegram.deleted).as("nothing is deleted before its time").isEmpty();

		clock.advanceBy(Duration.ofHours(3));
		expiry.sweep();

		assertThat(telegram.deleted).as("the bot's own message, by id").containsExactly(100L);
		assertThat(expiry.pendingCount()).as("a deleted reply is not retried forever").isZero();
	}

	@Test
	@DisplayName("expiry off means nothing is ever deleted")
	void expiryOffDeletesNothing() {
		RecordingTelegram telegram = new RecordingTelegram();
		MovableClock clock = new MovableClock(CLOCK.instant());
		ReplyExpiryService expiry = new ReplyExpiryService(telegram, Duration.ZERO, clock);

		expiry.schedule(ALLOWED, List.of(1L, 2L));
		clock.advanceBy(Duration.ofDays(30));
		expiry.sweep();

		assertThat(telegram.deleted).isEmpty();
	}

	/** The stored pointer under the poller's own posture (redact is on in these properties). */
	private static void storedConversation(String resumeId, Instant completedAt) {
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation(
				resumeId, completedAt, true, "claude"));
	}

	/** A backend that records the resume id it was handed and continues as {@code next}. */
	private static AnswerBackendService capturing(AtomicReference<String> seen, String next) {
		return (question, resume) -> {
			seen.set(resume);
			return new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE,
					next, false);
		};
	}

	@Test
	@DisplayName("a question inside the window resumes the stored conversation")
	void insideWindowResumes() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		AtomicReference<String> resumed = new AtomicReference<>();

		poller(new RecordingTelegram(), capturing(resumed, "resume-2"), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "and the second one?"));

		assertThat(resumed.get()).isEqualTo("resume-1");
		// The conversation now stands at the new answer, delivered at this clock's now.
		ChatConversationRepository.Conversation stored =
				conversations.read(ALLOWED).orElseThrow();
		assertThat(stored.resumeId()).isEqualTo("resume-2");
		assertThat(stored.completedAt()).isEqualTo(CLOCK.instant());
	}

	@Test
	@DisplayName("a question after the window starts fresh")
	void outsideWindowStartsFresh() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(9)));
		AtomicReference<String> resumed = new AtomicReference<>("unset");

		poller(new RecordingTelegram(), capturing(resumed, "resume-2"), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "new topic"));

		assertThat(resumed.get()).as("nine hours beats an eight-hour window").isNull();
		assertThat(conversations.read(ALLOWED).orElseThrow().resumeId()).isEqualTo("resume-2");
	}

	@Test
	@DisplayName("a zero window never resumes — the off switch")
	void zeroWindowNeverResumes() {
		storedConversation("resume-1", CLOCK.instant());
		AtomicReference<String> resumed = new AtomicReference<>("unset");

		poller(new RecordingTelegram(), capturing(resumed, null), offsets,
				properties(false, Duration.ZERO, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(resumed.get()).isNull();
	}

	@Test
	@DisplayName("a completion stamped in the future never resumes — clock steps do not defeat the window")
	void futureCompletionNeverResumes() {
		// A backwards clock step or a faster-clocked second host: elapsed time is negative,
		// which must read as expired, not as inside every window including the zero one.
		storedConversation("resume-1", CLOCK.instant().plus(Duration.ofMinutes(3)));
		AtomicReference<String> resumed = new AtomicReference<>("unset");

		poller(new RecordingTelegram(), capturing(resumed, null), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(resumed.get()).isNull();
	}

	@Test
	@DisplayName("a redaction posture change severs the conversation")
	void postureChangeSevers() {
		// Held under redact-off, resumed under redact-on: the old transcript is full of the
		// figures redaction now forbids, and resuming it would hand them back as context.
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation(
				"resume-1", CLOCK.instant().minus(Duration.ofHours(1)), false, "claude"));
		AtomicReference<String> resumed = new AtomicReference<>("unset");

		poller(new RecordingTelegram(), capturing(resumed, null), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(resumed.get()).isNull();
	}

	@Test
	@DisplayName("an undelivered answer does not advance the conversation")
	void undeliveredAnswerKeepsThePointer() {
		Instant before = CLOCK.instant().minus(Duration.ofHours(1));
		storedConversation("resume-1", before);
		RecordingTelegram telegram = new RecordingTelegram();
		// Plain-text mode has no retry, so one refused send is a failed delivery.
		telegram.failFirstSendWith = new IllegalStateException("telegram unreachable");

		poller(telegram, capturing(new AtomicReference<>(), "resume-2"), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(conversations.read(ALLOWED))
				.as("the user never saw the answer, so the next question must not resume it")
				.contains(new ChatConversationRepository.Conversation("resume-1", before, true, "claude"));
	}

	@Test
	@DisplayName("a refused resume clears the dead pointer, even when delivery then fails")
	void refusedResumeClearsTheDeadPointer() {
		storedConversation("resume-dead", CLOCK.instant().minus(Duration.ofHours(1)));
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.failFirstSendWith = new IllegalStateException("telegram unreachable");
		// The backend already fell back fresh: degraded, and the fresh turn carried no id.
		AnswerBackendService degradedBackend = (question, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null, true);

		poller(telegram, degradedBackend, offsets, properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(conversations.read(ALLOWED))
				.as("a pointer the CLI refused must not be offered to the next question")
				.isEmpty();
	}

	@Test
	@DisplayName("a refusal whose retry failed clears the pointer, though no answer was produced")
	void failedRetryAfterRefusalClearsThePointer() {
		storedConversation("resume-dead", CLOCK.instant().minus(Duration.ofHours(1)));
		AnswerBackendService lostContinuity = (question, resume) -> {
			throw new BackendException("model unavailable", true);
		};

		poller(new RecordingTelegram(), lostContinuity, offsets, properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(conversations.read(ALLOWED))
				.as("the refusal happened even though the retry produced nothing")
				.isEmpty();
	}

	@Test
	@DisplayName("the completion audit record carries the degraded flag")
	void degradedReachesTheAuditRecord() {
		List<ChatAuditEntity> written = new ArrayList<>();
		ChatAuditService audit = new ChatAuditService(written::add, true, true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();
		AnswerBackendService degradedBackend = (question, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, "r-2", true);

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry(degradedBackend), offsets, conversations, selections, audit,
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, "and the second one?"));

		assertThat(written.getLast().degraded())
				.as("lost continuity must be visible in the evidence layer")
				.isTrue();
	}

	// ── the session behind the exchange ──────────────────────────────────────

	/** Collects what the audit would have stored, so the rows themselves can be read. */
	private static List<ChatAuditEntity> auditedRun(AnswerBackendService backend, String question) {
		List<ChatAuditEntity> written = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry(backend), offsets, conversations, selections,
				new ChatAuditService(written::add, true, true, CLOCK),
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, question));
		return written;
	}

	@Test
	@DisplayName("both records of a resumed exchange name the same session")
	void sessionIdSpansTheWholeExchange() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		// Resuming does not rename a session, so the id handed in is the id that comes back.
		AnswerBackendService continuing = (q, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, resume, false);

		List<ChatAuditEntity> written = auditedRun(continuing, "and the second one?");

		// The property the whole field exists for: count the rows sharing an id and you have
		// counted the turns of one conversation.
		assertThat(written).extracting(ChatAuditEntity::sessionId)
				.containsExactly("resume-1", "resume-1");
	}

	@Test
	@DisplayName("a question that starts fresh has no session until the answer names one")
	void freshExchangeNamesTheSessionItBegan() {
		AnswerBackendService starting = (q, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, "s-new", false);

		List<ChatAuditEntity> written = auditedRun(starting, "how am I doing?");

		// The receipt is written before the model has run, so there is genuinely nothing to name.
		assertThat(written.getFirst().sessionId()).isNull();
		assertThat(written.getLast().sessionId()).isEqualTo("s-new");
	}

	@Test
	@DisplayName("a degraded exchange records the session it left and the one it started")
	void degradedExchangeShowsTheBreak() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		AnswerBackendService degradedBackend = (q, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, "r-2", true);

		List<ChatAuditEntity> written = auditedRun(degradedBackend, "and the second one?");

		// Where a conversation ends and its replacement begins — the pair, not the flag alone,
		// is what makes the break countable.
		assertThat(written.getFirst().sessionId()).isEqualTo("resume-1");
		assertThat(written.getLast().sessionId()).isEqualTo("r-2");
	}

	@Test
	@DisplayName("a failure inside a conversation is still placed in it")
	void failedAnswerKeepsTheSessionItRanIn() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		AnswerBackendService broken = (q, resume) -> {
			throw new BackendException("the model took longer than 120s");
		};

		List<ChatAuditEntity> written = auditedRun(broken, "and the second one?");

		// The run failed; it failed inside that conversation, and the turn belongs to its history.
		assertThat(written.getLast().sessionId()).isEqualTo("resume-1");
	}

	@Test
	@DisplayName("a refusal whose retry failed names no session rather than the dead one")
	void refusedResumeNamesNoSession() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		AnswerBackendService refusing = (q, resume) -> {
			throw new BackendException("no conversation found", true);
		};

		List<ChatAuditEntity> written = auditedRun(refusing, "and the second one?");

		// The old id is provably wrong — the CLI just rejected it — and no new one was reached.
		assertThat(written.getLast().sessionId()).isNull();
	}

	@Test
	@DisplayName("a partly delivered answer still advances the conversation")
	void partialDeliveryAdvancesThePointer() {
		storedConversation("resume-1", CLOCK.instant().minus(Duration.ofHours(1)));
		RecordingTelegram telegram = new RecordingTelegram();
		// Part of the reply reached the chat before the send failed: the user is looking at
		// this turn, so their follow-up must resume it, not the one before.
		telegram.failFirstSendWith = TelegramTestFailures.partialSend("rate limited", 429,
				List.of(900L), "the rest");

		poller(telegram, capturing(new AtomicReference<>(), "resume-2"), offsets,
				properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(conversations.read(ALLOWED).orElseThrow().resumeId()).isEqualTo("resume-2");
	}

	@Test
	@DisplayName("a backwards clock step re-checks the session mode instead of serving the cache")
	void backwardsClockStepReChecksTheMode() {
		MovableClock clock = new MovableClock(CLOCK.instant());
		AtomicInteger checks = new AtomicInteger();
		RecordingTelegram telegram = new RecordingTelegram();
		ChatPollerService poller = new ChatPollerService(properties(false, Duration.ZERO),
				telegram, new ChatAuthorisationService(ALLOWED), registry(answering("ok")), offsets, conversations, selections, silentAudit(),
				new ReplyExpiryService(telegram, Duration.ZERO, clock),
				() -> { checks.incrementAndGet(); return SessionMode.READ_ONLY; }, false, clock);

		poller.currentMode();
		clock.rewind(Duration.ofMinutes(2));
		poller.currentMode();

		assertThat(checks.get())
				.as("negative elapsed time is a clock step, not freshness")
				.isEqualTo(2);
	}

	@Test
	@DisplayName("a failed answer leaves the stored conversation where it was")
	void failedAnswerLeavesTheConversation() {
		Instant before = CLOCK.instant().minus(Duration.ofHours(1));
		storedConversation("resume-1", before);
		AnswerBackendService broken = (question, resume) -> {
			throw new BackendException("model unavailable");
		};

		poller(new RecordingTelegram(), broken, offsets, properties(false, Duration.ZERO))
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(conversations.read(ALLOWED)).contains(
				new ChatConversationRepository.Conversation("resume-1", before, true, "claude"));
	}

	/** A clock the test moves, so expiry is exercised by time rather than by call count. */
	private static final class MovableClock extends Clock {

		private Instant now;

		MovableClock(Instant now) {
			this.now = now;
		}

		void advanceBy(Duration amount) {
			this.now = this.now.plus(amount);
		}

		void rewind(Duration amount) {
			this.now = this.now.minus(amount);
		}

		@Override
		public Instant instant() {
			return this.now;
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}

	/** Two providers, "a" the default; "b" starts by running {@code startB}. */
	private static ChatProviderRegistryService two(AnswerBackendService a, AnswerBackendService b,
			Runnable startB) {
		Map<String, Provider> providers = new HashMap<>();
		providers.put("a", new Provider("a", "claude", "model-a", a, () -> { }));
		providers.put("b", new Provider("b", "antigravity", "model-b", b, startB));
		return new ChatProviderRegistryService("a", providers);
	}

	private static ChatPollerService pollerWith(RecordingTelegram telegram,
			ChatProviderRegistryService registry, ChatAuditService audit) {
		return new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), registry, offsets, conversations, selections,
				audit, new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK);
	}

	/** A backend that answers with its own name, and records that it was asked. */
	private static AnswerBackendService named(String name, List<String> asked) {
		return (question, resume) -> {
			asked.add(name);
			return new AnswerBackendService.Answer("from " + name,
					AnswerBackendService.Usage.NONE, null, false);
		};
	}

	@Test
	@DisplayName("the switch command routes the next reply, is confirmed, and reaches no model")
	void switchRoutesTheNextReply() {
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		ChatPollerService poller = pollerWith(telegram,
				two(named("a", asked), named("b", asked), () -> { }), silentAudit());

		poller.handle(new TelegramClient.Update(1, ALLOWED, "/Use B"));
		poller.handle(new TelegramClient.Update(2, ALLOWED, "status?"));

		assertThat(telegram.sent.get(0)).contains("Now answering with b (model-b)");
		// The header names the run that happened, not the configured default.
		assertThat(telegram.sent.get(1)).contains("from b").contains("model-b · b");
		assertThat(asked).as("the command itself reached no model").containsExactly("b");
		assertThat(selections.read(ALLOWED)).as("stored, so it survives a restart").contains("b");
	}

	@Test
	@DisplayName("/login starts the sign-in, replies with its link, and reaches no model")
	void loginStartsTheSignInWithoutAModel() {
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		ChatSignInService signIn = mock(ChatSignInService.class);
		when(signIn.start())
				.thenReturn("🔑 Read-only sign-in started.\nhttps://example.test/activate?user_code=AB-CD");
		ChatPollerService poller = pollerWith(telegram,
				two(named("a", asked), named("b", asked), () -> { }), silentAudit());
		poller.signInWith(signIn);

		poller.handle(new TelegramClient.Update(1, ALLOWED, "/login"));

		assertThat(telegram.sent.get(0)).contains("https://example.test/activate?user_code=AB-CD");
		assertThat(asked).as("the command reached no model").isEmpty();
		verify(signIn).start();
	}

	@Test
	@DisplayName("/login with no sign-in wired says so and names the command")
	void loginWithoutSignInSaysSo() {
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();

		pollerWith(telegram, two(named("a", asked), named("b", asked), () -> { }), silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "/login"));

		assertThat(telegram.sent.get(0)).contains("isn't available").contains("--local-read-only");
		assertThat(asked).isEmpty();
	}

	@Test
	@DisplayName("/login from any other chat starts nothing")
	void loginFromAStrangerStartsNothing() {
		ChatSignInService signIn = mock(ChatSignInService.class);
		ChatPollerService poller = pollerWith(new RecordingTelegram(),
				two(named("a", new ArrayList<>()), named("b", new ArrayList<>()), () -> { }),
				silentAudit());
		poller.signInWith(signIn);

		poller.handle(new TelegramClient.Update(1, "someone-else", "/login"));

		verifyNoInteractions(signIn);
	}

	@Test
	@DisplayName("prose that mentions /login goes to the model and starts nothing")
	void proseDoesNotSignIn() {
		List<String> asked = new ArrayList<>();
		ChatSignInService signIn = mock(ChatSignInService.class);
		ChatPollerService poller = pollerWith(new RecordingTelegram(),
				two(named("a", asked), named("b", asked), () -> { }), silentAudit());
		poller.signInWith(signIn);

		poller.handle(new TelegramClient.Update(1, ALLOWED, "how does /login work?"));

		assertThat(asked).containsExactly("a");
		verifyNoInteractions(signIn);
	}

	@Test
	@DisplayName("prose that mentions a provider does not switch")
	void proseDoesNotSwitch() {
		List<String> asked = new ArrayList<>();

		pollerWith(new RecordingTelegram(), two(named("a", asked), named("b", asked), () -> { }),
				silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "should I /use b instead?"));

		assertThat(asked).containsExactly("a");
		assertThat(selections.read(ALLOWED)).isEmpty();
	}

	@Test
	@DisplayName("the bare command reports the current provider and the alternatives")
	void bareCommandReports() {
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();

		pollerWith(telegram, two(named("a", asked), named("b", asked), () -> { }), silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "/use"));

		assertThat(telegram.sent.get(0)).contains("Answering with a (model-a). Available: a, b.");
		assertThat(asked).isEmpty();
	}

	@Test
	@DisplayName("an unknown provider is refused naming what is available; the choice stands")
	void unknownProviderIsRefused() {
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		selections.write(ALLOWED, "b");

		pollerWith(telegram, two(named("a", asked), named("b", asked), () -> { }), silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "/use c"));

		assertThat(telegram.sent.get(0)).contains("No provider named \"c\"")
				.contains("Available: a, b.").contains("Still answering with b (model-b)");
		assertThat(selections.read(ALLOWED)).contains("b");
		assertThat(asked).isEmpty();
	}

	@Test
	@DisplayName("a provider that cannot start is refused naming the condition")
	void unstartableProviderIsRefused() {
		RecordingTelegram telegram = new RecordingTelegram();

		pollerWith(telegram, two(answering("from a"), answering("from b"), () -> {
			throw new IllegalStateException("no sign-in file");
		}), silentAudit()).handle(new TelegramClient.Update(1, ALLOWED, "/use b"));

		assertThat(telegram.sent.get(0)).contains("Can't switch to b — no sign-in file.")
				.contains("Still answering with a (model-a)");
		assertThat(selections.read(ALLOWED)).isEmpty();
	}

	@Test
	@DisplayName("a switch severs the conversation, and the new provider starts fresh")
	void switchSeversTheConversation() {
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation("resume-a",
				CLOCK.instant(), true, "a"));
		AtomicReference<String> handedToB = new AtomicReference<>("unset");
		RecordingTelegram telegram = new RecordingTelegram();
		ChatPollerService poller = pollerWith(telegram,
				two(answering("from a"), capturing(handedToB, "resume-b"), () -> { }), silentAudit());

		poller.handle(new TelegramClient.Update(1, ALLOWED, "/use b"));
		assertThat(conversations.read(ALLOWED)).as("severed on the switch").isEmpty();

		poller.handle(new TelegramClient.Update(2, ALLOWED, "and then?"));
		assertThat(handedToB.get()).isNull();
		assertThat(conversations.read(ALLOWED).orElseThrow().provider()).isEqualTo("b");
	}

	@Test
	@DisplayName("a pointer another provider issued is never presented, however fresh")
	void foreignPointerIsNotPresented() {
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation("resume-a",
				CLOCK.instant(), true, "a"));
		selections.write(ALLOWED, "b");
		AtomicReference<String> handedToB = new AtomicReference<>("unset");

		pollerWith(new RecordingTelegram(),
				two(answering("from a"), capturing(handedToB, null), () -> { }), silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "and then?"));

		assertThat(handedToB.get()).isNull();
	}

	@Test
	@DisplayName("a refused resume forgets the pointer, not the provider")
	void refusedResumeKeepsTheProvider() {
		selections.write(ALLOWED, "b");
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation("resume-b",
				CLOCK.instant(), true, "b"));
		AnswerBackendService degraded = (question, resume) -> new AnswerBackendService.Answer(
				"fresh", AnswerBackendService.Usage.NONE, "resume-b2", true);
		List<String> asked = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();

		pollerWith(telegram, two(named("a", asked), degraded, () -> { }), silentAudit())
				.handle(new TelegramClient.Update(1, ALLOWED, "again?"));

		assertThat(selections.read(ALLOWED)).contains("b");
		assertThat(asked).as("the default did not answer in its place").isEmpty();
		assertThat(telegram.sent.get(0)).contains("fresh");
	}

	@Test
	@DisplayName("every audit record names the provider and model that ran, not the default")
	void auditNamesTheProviderThatRan() {
		List<ChatAuditEntity> written = new ArrayList<>();
		RecordingTelegram telegram = new RecordingTelegram();
		ChatPollerService poller = pollerWith(telegram,
				two(answering("from a"), answering("from b"), () -> { }),
				new ChatAuditService(written::add, true, true, CLOCK));

		poller.handle(new TelegramClient.Update(1, ALLOWED, "/use b"));
		poller.handle(new TelegramClient.Update(2, ALLOWED, "status?"));

		// The switch itself, then the receipt and the completion of the question.
		assertThat(written).extracting(ChatAuditEntity::backend).containsExactly("b", "b", "b");
		assertThat(written.getLast().model()).isEqualTo("model-b");
	}

	@Test
	@DisplayName("a chosen provider that cannot start is reported, never answered around")
	void unavailableProviderIsReported() {
		selections.write(ALLOWED, "b");
		RecordingTelegram telegram = new RecordingTelegram();

		pollerWith(telegram, two(answering("from a"), answering("from b"), () -> {
			throw new IllegalStateException("no sign-in file");
		}), silentAudit()).handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		assertThat(telegram.sent.get(0)).contains("Couldn't answer that")
				.contains("the b provider is unavailable: no sign-in file")
				.doesNotContain("from a");
	}

	@Test
	@DisplayName("the console's switch is /use's own: same store, same refusals, conversation severed")
	void consoleSwitchIsUse() {
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation("resume-a",
				CLOCK.instant(), true, "a"));
		ChatPollerService poller = pollerWith(new RecordingTelegram(),
				two(answering("from a"), answering("from b"), () -> { }), silentAudit());

		assertThat(poller.use("b").switched()).as("nobody would answer").isFalse();
		assertThat(poller.refusal("b")).hasValueSatisfying(why -> assertThat(why).contains("not running"));
		poller.started();
		assertThat(poller.refusal("a")).hasValueSatisfying(why -> assertThat(why).contains("Already answering"));
		assertThat(poller.refusal("c")).hasValueSatisfying(why -> assertThat(why).contains("No provider named"));
		assertThat(poller.refusal("b")).isEmpty();
		assertThat(poller.use("b").switched()).isTrue();

		assertThat(selections.read(ALLOWED)).contains("b");
		assertThat(conversations.read(ALLOWED)).isEmpty();
		assertThat(poller.choices()).filteredOn(ChatProviderSwitchService.Choice::answering)
				.extracting(ChatProviderSwitchService.Choice::name).containsExactly("b");
	}
}
