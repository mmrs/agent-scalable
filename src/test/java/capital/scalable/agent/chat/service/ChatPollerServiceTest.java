package capital.scalable.agent.chat.service;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
import capital.scalable.agent.chat.entity.ChatAuditEntity;
import capital.scalable.agent.chat.repository.DiscardingChatAuditRepository;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.chat.repository.ChatConversationDocumentRepository;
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

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		offsets = new MongoChatOffsetRepository(
				mongo.repository(ChatOffsetDocumentRepository.class));
		conversations = new MongoChatConversationRepository(
				mongo.repository(ChatConversationDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.dropDatabase();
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
		return new ChatProperties(true, "claude", "claude-haiku-4-5-20251001", true,
				html ? "html" : "plain", true, Duration.ofMinutes(5), expiry, false,
				Duration.ofDays(30), Duration.ofSeconds(1),
				Duration.ofSeconds(1), window,
				Duration.ofSeconds(1), Duration.ofSeconds(1),
				Duration.ofMinutes(5), 0, Duration.ZERO,
				"test-token", ALLOWED,
				new ChatProperties.ClaudeProperties("claude", List.of()));
	}

	private static ChatAuditService silentAudit() {
		return new ChatAuditService(new DiscardingChatAuditRepository(), false, "claude",
				"m", true, CLOCK);
	}

	private static ChatPollerService poller(RecordingTelegram telegram, AnswerBackendService backend,
			ChatOffsetRepository offsets, ChatProperties properties) {
		return new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED), backend,
				offsets, conversations, silentAudit(),
				new ReplyExpiryService(telegram, properties.expireRepliesAfter(), CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK);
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
		ChatAuditService audit = new ChatAuditService(written::add, true, "claude", "m", true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();

		AnswerBackendService slow = (question, resume) -> {
			// Mid-answer: the receipt must already be stored, and it must carry the question.
			assertThat(written).hasSize(1);
			assertThat(written.getFirst().question()).isEqualTo("status?");
			assertThat(written.getFirst().answer()).isNull();
			return new AnswerBackendService.Answer("All quiet.", AnswerBackendService.Usage.NONE, null, false);
		};

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), slow, offsets, conversations, audit,
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK)
				.handle(new TelegramClient.Update(1, ALLOWED, "status?"));

		// Two records, one exchange: the receipt, then what came back.
		assertThat(written).hasSize(2);
		assertThat(written.getFirst().exchangeId()).isEqualTo(written.getLast().exchangeId());
		// What was sent, header and all — the audit records the message, not the raw answer.
		assertThat(written.getLast().answer()).contains("All quiet.").contains("CLI session");
		// Two records on the happy path: a failed send would append a third.
		assertThat(written.getLast().error()).isNull();
	}

	@Test
	@DisplayName("a reply that never arrives is recorded as such, beside the answer that was written")
	void failedDeliveryIsRecorded() {
		// The answer is stored before the send, so without this the transcript would show a reply
		// the user never received and read as though it had arrived.
		List<ChatAuditEntity> written = new java.util.ArrayList<>();
		ChatAuditService audit = new ChatAuditService(written::add, true, "claude", "m", true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();
		telegram.failFirstSendWith = new IllegalStateException("telegram unreachable");

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), answering("All quiet."),
				offsets, conversations, audit,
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
				.contains("MONITOR — suggests, never trades")
				.contains("Haiku 4.5")
				.endsWith("All quiet.");
	}

	@Test
	@DisplayName("a failed session check reports UNKNOWN rather than the reassuring answer")
	void failedModeCheckSaysUnknown() {
		RecordingTelegram telegram = new RecordingTelegram();
		ChatProperties properties = properties(true, Duration.ZERO);
		ChatPollerService poller = new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED),
				answering("All quiet."), offsets, conversations, silentAudit(),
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
		ChatPollerService poller = new ChatPollerService(properties, telegram, new ChatAuthorisationService(ALLOWED),
				answering("All quiet."), offsets, conversations, silentAudit(), expiry,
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

	// ── the conversation window ──────────────────────────────────────────────

	/** The stored pointer under the poller's own posture (redact is on in these properties). */
	private static void storedConversation(String resumeId, Instant completedAt) {
		conversations.write(ALLOWED, new ChatConversationRepository.Conversation(
				resumeId, completedAt, true));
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
				"resume-1", CLOCK.instant().minus(Duration.ofHours(1)), false));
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
				.contains(new ChatConversationRepository.Conversation("resume-1", before, true));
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
		ChatAuditService audit = new ChatAuditService(written::add, true, "claude", "m", true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();
		AnswerBackendService degradedBackend = (question, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, "r-2", true);

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), degradedBackend, offsets, conversations, audit,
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
				new ChatAuthorisationService(ALLOWED), backend, offsets, conversations,
				new ChatAuditService(written::add, true, "claude", "m", true, CLOCK),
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
				telegram, new ChatAuthorisationService(ALLOWED), answering("ok"), offsets,
				conversations, silentAudit(),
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
				new ChatConversationRepository.Conversation("resume-1", before, true));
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
}
