package capital.scalable.agent.chat.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Retrying a report upload, against a stand-in for Telegram.
 *
 * <p>Telegram answered a 49 KB file with Gateway Timeout on 13.08.2026 and the report was lost —
 * the send path had no retry, so the only thing that retried was the model, at the cost of the
 * whole answer budget.
 *
 * <p>Driven over real HTTP rather than by subclassing the client, because the behaviour under test
 * is which responses come back and how many requests go out. A stub that counts calls would pass
 * whatever the client did with the error code.
 */
class TelegramSendRetryTest {

	private static final String TOKEN = "123456:test-token";

	private static final String OK = "{\"ok\":true,\"result\":true}";

	private static final String GATEWAY_TIMEOUT =
			"{\"ok\":false,\"error_code\":504,\"description\":\"Gateway Timeout\"}";

	/** What Telegram says about a request it will refuse identically forever. */
	private static final String BAD_REQUEST =
			"{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: chat not found\"}";

	private HttpServer server;

	private String base;

	private final AtomicInteger uploads = new AtomicInteger();

	/** Replies consumed in order; the last repeats once exhausted. */
	private final List<String> responses = new CopyOnWriteArrayList<>();

	@TempDir
	private Path directory;

	private Path report;

	@BeforeEach
	void startFakeTelegram() throws IOException {
		this.report = this.directory.resolve("20260813 - Realized P&L.html");
		Files.writeString(this.report, "<html><body>realized</body></html>");

		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", exchange -> {
			// The body is multipart, not JSON — read and discard it, or the client blocks on a
			// half-consumed request while waiting for a response that is not coming.
			exchange.getRequestBody().readAllBytes();
			this.uploads.incrementAndGet();

			String reply = this.responses.size() <= 1 ? this.responses.get(0)
					: this.responses.remove(0);
			byte[] body = reply.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.contains("\"ok\":true") ? 200 : 502, body.length);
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

	/** Zero backoff: the policy under test is how many attempts, not how long they wait. */
	private TelegramClient clientWith(int retries) {
		return new TelegramClient(TOKEN, Duration.ofSeconds(1), Duration.ofSeconds(2), this.base,
				retries, Duration.ZERO);
	}

	private void send(TelegramClient client) {
		client.sendDocument("4242", this.report, "Realized P&L");
	}

	@Test
	@DisplayName("a gateway timeout is tried again and the second attempt delivers")
	void transientFailureIsRetried() {
		this.responses.add(GATEWAY_TIMEOUT);
		this.responses.add(OK);

		send(clientWith(2));

		assertThat(this.uploads).hasValue(2);
	}

	@Test
	@DisplayName("retrying is bounded, and the failure still reaches the caller")
	void retriesAreBounded() {
		// The half that proves this can fail: without a bound a permanently sick endpoint would
		// hang the poller instead of reporting, and the caller would never learn the report was lost.
		this.responses.add(GATEWAY_TIMEOUT);

		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> send(clientWith(2)))
				.satisfies(ex -> assertThat(ex.getMessage())
						.contains("sendDocument").doesNotContain(TOKEN));

		assertThat(this.uploads).as("one attempt plus the two configured retries").hasValue(3);
	}

	@Test
	@DisplayName("a request Telegram refused is not sent again")
	void rejectedRequestIsNotRetried() {
		// The guard that matters. A 400 describes the request, so every retry fails identically —
		// retrying one only turns a clear failure into a slow one. Were isTransient() to answer
		// true for 4xx, this would read three uploads instead of one.
		this.responses.add(BAD_REQUEST);

		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> send(clientWith(2)));

		assertThat(this.uploads).hasValue(1);
	}

	@Test
	@DisplayName("configured for no retries, one failure is one attempt")
	void noRetriesConfiguredMeansOneAttempt() {
		// Pins the default the other constructors hand out, so adding retries cannot quietly
		// change what an existing caller does.
		this.responses.add(GATEWAY_TIMEOUT);

		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> send(clientWith(0)));

		assertThat(this.uploads).hasValue(1);
	}
}
