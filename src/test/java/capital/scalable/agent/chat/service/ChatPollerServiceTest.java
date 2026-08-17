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
import capital.scalable.agent.chat.repository.ChatOffsetDocumentRepository;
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

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		offsets = new MongoChatOffsetRepository(
				mongo.repository(ChatOffsetDocumentRepository.class));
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
		return new ChatProperties(true, "claude", "claude-haiku-4-5-20251001", true,
				html ? "html" : "plain", true, Duration.ofMinutes(5), expiry, false,
				Duration.ofDays(30), Duration.ofSeconds(1),
				Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1),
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
				offsets, silentAudit(),
				new ReplyExpiryService(telegram, properties.expireRepliesAfter(), CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK);
	}

	private static AnswerBackendService answering(String text) {
		return question -> new AnswerBackendService.Answer(text, AnswerBackendService.Usage.NONE);
	}

	@Test
	@DisplayName("the question is recorded before the answer is asked for, not after it arrives")
	void questionIsRecordedOnReceipt() {
		// An answer can take minutes. Recording only on completion meant a process that died in
		// that window left no trace of the question at all — the exchange most worth having.
		List<ChatAuditEntity> written = new java.util.ArrayList<>();
		ChatAuditService audit = new ChatAuditService(written::add, true, "claude", "m", true, CLOCK);
		RecordingTelegram telegram = new RecordingTelegram();

		AnswerBackendService slow = question -> {
			// Mid-answer: the receipt must already be stored, and it must carry the question.
			assertThat(written).hasSize(1);
			assertThat(written.getFirst().question()).isEqualTo("status?");
			assertThat(written.getFirst().answer()).isNull();
			return new AnswerBackendService.Answer("All quiet.", AnswerBackendService.Usage.NONE);
		};

		new ChatPollerService(properties(false, Duration.ZERO), telegram,
				new ChatAuthorisationService(ALLOWED), slow, offsets, audit,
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
				offsets, audit,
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
		AnswerBackendService backend = question -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("secret", AnswerBackendService.Usage.NONE);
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
				answering("All quiet."), offsets, silentAudit(),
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
		AnswerBackendService broken = question -> {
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
		AnswerBackendService explodingOnce = question -> {
			if (calls.getAndIncrement() == 0) {
				throw new IllegalStateException("something unexpected");
			}
			return new AnswerBackendService.Answer("fine", AnswerBackendService.Usage.NONE);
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
		AnswerBackendService counting = question -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("hi", AnswerBackendService.Usage.NONE);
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
		AnswerBackendService counting = question -> {
			asked.incrementAndGet();
			return new AnswerBackendService.Answer("hi", AnswerBackendService.Usage.NONE);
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
				answering("All quiet."), offsets, silentAudit(), expiry,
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

	/** A clock the test moves, so expiry is exercised by time rather than by call count. */
	private static final class MovableClock extends Clock {

		private Instant now;

		MovableClock(Instant now) {
			this.now = now;
		}

		void advanceBy(Duration amount) {
			this.now = this.now.plus(amount);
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
