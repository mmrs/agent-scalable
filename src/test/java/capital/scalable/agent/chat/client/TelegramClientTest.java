package capital.scalable.agent.chat.client;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The bot token sits in the URL path, and it grants full control of the bot. Leaking it into a
 * message is the failure that matters here.
 */
class TelegramClientTest {

	private static final String TOKEN = "1234567890:AAHfake-token-value-for-testing-only";

	/**
	 * A closed local port. Requests fail immediately and deterministically, with no network and
	 * nothing sent to Telegram — the suite used to call the real API on every run and depend on
	 * those calls failing, which is slow, offline-fragile, and traffic a third party never asked
	 * for.
	 */
	private static final String NOWHERE = "http://127.0.0.1:1/bot";

	private static TelegramClient clientThatCannotConnect() {
		return new TelegramClient(TOKEN, Duration.ofMillis(50), NOWHERE);
	}

	private static String stackTraceOf(Throwable throwable) {
		StringWriter writer = new StringWriter();
		throwable.printStackTrace(new PrintWriter(writer));
		return writer.toString();
	}

	@org.junit.jupiter.api.Test
	@DisplayName("only the long poll outlives the server-side wait; replies use their own timeout")
	void replyTimeoutGovernsEverythingButThePoll() {
		// One timeout for both was how `agent.chat.reply-timeout` became a bound key nothing
		// read: a wedged send held its thread for the 45s poll window instead of the 10s the
		// operator configured.
		TelegramClient client = new TelegramClient(TOKEN, Duration.ofSeconds(30),
				Duration.ofSeconds(10), NOWHERE);

		assertThat(client.timeoutFor("getUpdates")).isEqualTo(Duration.ofSeconds(45));
		assertThat(client.timeoutFor("sendMessage")).isEqualTo(Duration.ofSeconds(10));
		assertThat(client.timeoutFor("deleteMessage")).isEqualTo(Duration.ofSeconds(10));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("an unconfigured client reports itself rather than calling anything")
	void unconfiguredIsReported(String token) {
		TelegramClient client = new TelegramClient(token, Duration.ofSeconds(1));

		assertThat(client.isConfigured()).isFalse();
		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> client.sendMessage("123", "hello"));
	}

	@Test
	@DisplayName("a failure names the method, never the URI that carries the token")
	void failureDoesNotLeakTheToken() {
		// Whatever goes wrong, a token in a log is a token the user later pastes somewhere.
		// assertThatThrownBy, not try/catch: a bare catch asserts nothing when nothing is thrown,
		// and this test passed with the client short-circuited to never fail.
		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> clientThatCannotConnect().getUpdates(0))
				.satisfies(ex -> {
					assertThat(ex.getMessage()).doesNotContain(TOKEN).contains("getUpdates");
					assertThat(stackTraceOf(ex)).doesNotContain(TOKEN);
				});
	}

	@Test
	@DisplayName("sending failures are equally quiet about the token")
	void sendFailureDoesNotLeak() {
		assertThatExceptionOfType(TelegramClient.TelegramException.class)
				.isThrownBy(() -> clientThatCannotConnect().sendMessage("123", "hello"))
				.satisfies(ex -> {
					assertThat(ex.getMessage()).doesNotContain(TOKEN).contains("sendMessage");
					assertThat(stackTraceOf(ex)).doesNotContain(TOKEN);
				});
	}

	@Test
	@DisplayName("a configured client reports itself configured")
	void configuredIsReported() {
		assertThat(new TelegramClient(TOKEN, Duration.ofSeconds(1)).isConfigured()).isTrue();
	}
}
