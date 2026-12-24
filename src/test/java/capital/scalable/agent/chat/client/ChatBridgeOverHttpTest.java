package capital.scalable.agent.chat.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.chat.repository.MongoChatProviderRepository;
import capital.scalable.agent.chat.repository.ChatProviderRepository;
import capital.scalable.agent.chat.repository.ChatStateDocumentRepository;
import capital.scalable.agent.chat.repository.DiscardingChatAuditRepository;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.chat.repository.ChatConversationRepository;
import capital.scalable.agent.chat.repository.ChatOffsetDocumentRepository;
import capital.scalable.agent.chat.repository.MongoChatConversationRepository;
import capital.scalable.agent.chat.repository.MongoChatOffsetRepository;
import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.chat.service.ChatPollerService;
import capital.scalable.agent.chat.service.ReplyExpiryService;
import capital.scalable.agent.config.ChatProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * The chat bridge driven over real HTTP, against a stand-in for Telegram.
 *
 * <p>Everything below this is covered by unit tests with the client subclassed away, so the
 * request bodies, response parsing, multi-part send and error codes have never run end to end.
 * This component has never met the real service; cutover is the first time it will.
 *
 * <p>So the parts a stubbed client cannot reach are the parts worth proving: that a question
 * arrives as JSON in the shape Telegram expects, that a 409 is recognised from the body rather
 * than the status line, and that the offset preventing re-answering is persisted from the wire.
 */
class ChatBridgeOverHttpTest {
	private static final String DATABASE = "agent_chat_bridge_test";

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
		// Seeded to zero: an empty store sends the poller down the backlog-resync path these
		// tests are not about.
		offsets.write(0);
	}


	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-08-09T10:00:00Z"),
			ZoneOffset.UTC);

	private static final String TOKEN = "123456:test-token";

	private static final String CHAT = "4242";

	/** One request the fake service received, reduced to what the assertions care about. */
	private record Received(String method, JsonNode body) {
	}

	private HttpServer server;

	private String base;

	private final List<Received> received = new CopyOnWriteArrayList<>();

	/** Queued replies, consumed in order; the last one repeats once exhausted. */
	private final List<String> updateResponses = new CopyOnWriteArrayList<>();

	private volatile String sendResponse =
			"{\"ok\":true,\"result\":{\"message_id\":900}}";

	@BeforeEach
	void startFakeTelegram() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			String method = path.substring(path.lastIndexOf('/') + 1);
			byte[] raw = exchange.getRequestBody().readAllBytes();
			this.received.add(new Received(method,
					MAPPER.readTree(new String(raw, StandardCharsets.UTF_8))));

			String reply = switch (method) {
				case "getUpdates" -> this.updateResponses.isEmpty()
						? "{\"ok\":true,\"result\":[]}"
						: this.updateResponses.size() == 1 ? this.updateResponses.get(0)
								: this.updateResponses.remove(0);
				case "sendMessage" -> this.sendResponse;
				default -> "{\"ok\":true,\"result\":true}";
			};
			byte[] body = reply.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		this.server.start();
		this.base = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/bot";
	}

	@AfterEach
	void stopFakeTelegram() {
		this.server.stop(0);
	}

	private TelegramClient client() {
		return new TelegramClient(TOKEN, Duration.ofSeconds(1), this.base);
	}

	/** One provider, "claude", answering with the backend given. */
	private static ChatProviderRegistryService registry(AnswerBackendService backend) {
		return new ChatProviderRegistryService("claude", Map.of("claude",
				new ChatProviderRegistryService.Provider("claude", "claude",
						"claude-haiku-4-5-20251001", backend, () -> { })));
	}

	private static ChatProperties properties() {
		return new ChatProperties(true, "claude",
				Map.of("claude", new ChatProperties.ProviderProperties("claude", "claude",
						"claude-haiku-4-5-20251001", List.of(), List.of(), List.of())), true, "html",
				true,
				Duration.ofMinutes(5), Duration.ZERO, false,
				Duration.ofDays(30),
				Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofHours(8),
				Duration.ofSeconds(1),
				Duration.ofSeconds(1), Duration.ofMinutes(5), TOKEN, CHAT,
				"playbooks",
				new ChatProperties.DatabaseProperties(""));
	}

	private ChatPollerService pollerWith(AnswerBackendService backend, ChatOffsetRepository offsets) {
		TelegramClient telegram = client();
		ChatProperties properties = properties();
		return new ChatPollerService(properties, telegram, new ChatAuthorisationService(CHAT), registry(backend), offsets, conversations, selections,
				new ChatAuditService(new DiscardingChatAuditRepository(), false, true,
						CLOCK),
				new ReplyExpiryService(telegram, Duration.ZERO, CLOCK),
				() -> SessionMode.READ_ONLY, false, CLOCK);
	}

	private void queueUpdate(long updateId, String chatId, String text) {
		this.updateResponses.add(("""
				{"ok":true,"result":[{"update_id":%d,
				 "message":{"message_id":7,"chat":{"id":%s},"text":"%s"}}]}""")
				.formatted(updateId, chatId, text));
	}

	private List<Received> of(String method) {
		List<Received> matching = new ArrayList<>();
		this.received.stream().filter(r -> r.method().equals(method)).forEach(matching::add);
		return matching;
	}

	@Test
	@DisplayName("a question makes the round trip and the answer comes back over the wire")
	void answersOverHttp() {
		queueUpdate(500, CHAT, "how am I doing?");

		pollerWith((question, resume) -> new AnswerBackendService.Answer("**All quiet.**",
				AnswerBackendService.Usage.NONE, null, false), offsets).runCycle();

		assertThat(of("getUpdates")).hasSize(1);
		assertThat(of("getUpdates").get(0).body().get("allowed_updates").get(0).asString())
				.as("only messages are requested; every other update type costs poll bandwidth")
				.isEqualTo("message");

		assertThat(of("sendMessage")).hasSize(1);
		JsonNode sent = of("sendMessage").get(0).body();
		assertThat(sent.get("chat_id").asString()).isEqualTo(CHAT);
		assertThat(sent.get("parse_mode").asString()).isEqualTo("HTML");
		assertThat(sent.get("text").asString())
				.as("the model's Markdown reaches Telegram as the HTML subset it renders")
				.contains("<b>All quiet.</b>")
				.contains("READ-ONLY");

		assertThat(offsets.read()).as("the queue position moves past the answered message")
				.contains(501L);
	}

	@Test
	@DisplayName("the offset actually sent is the stored one, so nothing is answered twice")
	void offsetIsSentOnTheNextPoll() {
		queueUpdate(500, CHAT, "first");
		ChatPollerService poller = pollerWith(
				(question, resume) -> new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null, false), offsets);

		poller.runCycle();
		this.updateResponses.clear();
		poller.runCycle();

		assertThat(of("getUpdates")).hasSize(2);
		assertThat(of("getUpdates").get(0).body().get("offset").asLong()).isZero();
		assertThat(of("getUpdates").get(1).body().get("offset").asLong())
				.as("the second poll must acknowledge the first message, or it arrives again")
				.isEqualTo(501L);
	}

	@Test
	@DisplayName("an update that is no message is passed over, or it would come back on every poll")
	void anEditedMessageAdvancesTheQueue() {
		this.updateResponses.add("{\"ok\":true,\"result\":[{\"update_id\":700,\"edited_message\":{\"message_id\":7}}]}");

		pollerWith((question, resume) -> {
			throw new AssertionError("the model must not be asked");
		}, offsets).runCycle();

		assertThat(offsets.read()).contains(701L);
	}

	@Test
	@DisplayName("a message from another chat is refused before the model is asked")
	void unauthorisedChatNeverReachesTheModel() {
		queueUpdate(500, "9999", "how am I doing?");

		pollerWith((question, resume) -> {
			throw new AssertionError("the model must not be asked");
		}, offsets).runCycle();

		assertThat(of("sendMessage")).as("nothing may go out for an unauthorised chat").isEmpty();
	}

	@Test
	@DisplayName("a 409 is recognised from the response body, not the status line")
	void conflictIsRecognised() {
		// Telegram answers HTTP 200 with ok:false for this, so a status-code check would miss it
		// entirely and treat a permanent condition as a transient one.
		this.updateResponses.add("""
				{"ok":false,"error_code":409,"description":"Conflict: terminated by other getUpdates request"}""");

		TelegramClient.TelegramException thrown = catchThrowableOfType(TelegramClient.TelegramException.class,
						() -> client().getUpdates(0));

		assertThat(thrown.isPollerConflict()).isTrue();
		assertThat(thrown.getMessage()).doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("a rejected reply is retried as plain text over the wire")
	void refusedMarkupIsRetriedFlat() {
		queueUpdate(500, CHAT, "how am I doing?");
		this.sendResponse = """
				{"ok":false,"error_code":400,"description":"Bad Request: can't parse entities"}""";

		pollerWith((question, resume) -> new AnswerBackendService.Answer("**All quiet.**",
				AnswerBackendService.Usage.NONE, null, false), offsets).runCycle();

		List<Received> sends = of("sendMessage");
		assertThat(sends).as("the HTML attempt and the plain-text retry").hasSize(2);
		assertThat(sends.get(0).body().has("parse_mode")).isTrue();
		assertThat(sends.get(1).body().has("parse_mode"))
				.as("the retry must carry no parse mode at all, or it is refused again")
				.isFalse();
		assertThat(sends.get(1).body().get("text").asString())
				.contains("All quiet.").doesNotContain("<b>");
	}

	@Test
	@DisplayName("a long answer arrives as several messages, none of them rejected for length")
	void longAnswerIsSplit() {
		queueUpdate(500, CHAT, "tell me everything");
		String longAnswer = ("A line about a holding that is long enough to matter.\n")
				.repeat(200);

		pollerWith((question, resume) -> new AnswerBackendService.Answer(longAnswer, AnswerBackendService.Usage.NONE, null, false),
				offsets).runCycle();

		List<Received> sends = of("sendMessage");
		assertThat(sends).hasSizeGreaterThan(1);
		assertThat(sends).allSatisfy(send -> assertThat(send.body().get("text").asString().length())
				.as("Telegram rejects a message over the limit outright — it does not truncate")
				.isLessThanOrEqualTo(TelegramClient.MAX_MESSAGE_LENGTH));
	}

	@Test
	@DisplayName("the bot token never appears in a failure message")
	void tokenIsNeverInAnError() {
		// The token is in the URL path, so any message built from the request would publish a
		// credential that grants full control of the bot.
		this.updateResponses.add("""
				{"ok":false,"error_code":401,"description":"Unauthorized"}""");

		assertThat(catchThrowable(() -> client().getUpdates(0)))
				.hasMessageNotContaining(TOKEN)
				.hasMessageContaining("getUpdates");
	}

	@Test
	@DisplayName("an expired reply is deleted by the id the wire returned")
	void expiredReplyIsDeletedByItsRealId() {
		queueUpdate(500, CHAT, "how am I doing?");
		TelegramClient telegram = client();
		// A clock that moves. Under a fixed one a positive window can never elapse, so the sweep
		// would report success by never having anything due — which is the test passing for the
		// wrong reason rather than the code being wrong.
		MovableClock clock = new MovableClock(CLOCK.instant());
		ReplyExpiryService expiry = new ReplyExpiryService(telegram, Duration.ofHours(2), clock);
		ChatPollerService poller = new ChatPollerService(properties(), telegram, new ChatAuthorisationService(CHAT), registry((question, resume) -> new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null, false)), offsets, conversations, selections,
				new ChatAuditService(new DiscardingChatAuditRepository(), false, true,
						clock),
				expiry, () -> SessionMode.READ_ONLY, false, clock);

		poller.runCycle();
		assertThat(of("deleteMessage")).as("nothing is deleted before its window is up").isEmpty();

		clock.advanceBy(Duration.ofHours(3));
		expiry.sweep();

		// 900 is what the fake service reported, not a number this test chose — an expiry that
		// deleted a made-up id would silently leave the reply in the chat forever.
		assertThat(of("deleteMessage")).isNotEmpty();
		assertThat(of("deleteMessage").get(0).body().get("message_id").asLong()).isEqualTo(900L);
	}

	/** A clock the test moves, so an elapsing window is exercised by time rather than by luck. */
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

	@Test
	@DisplayName("the fake service is actually being reached, so a green run means something")
	void theFakeServiceIsReached() throws Exception {
		assertThat(URLDecoder.decode(this.base, StandardCharsets.UTF_8)).startsWith("http://127.0.0.1");
		client().getUpdates(0);
		assertThat(this.received).isNotEmpty();
	}
}
