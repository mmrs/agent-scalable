package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.chat.service.PollerSupervisorService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A test run never picks up the operator's real credentials.
 *
 * <p>Written after it did. The profile files offered two candidate paths for the secrets file, and
 * the suite runs from {@code server/}, where the second one resolved to the real file at the
 * repository root.
 *
 * <p>Two tests began failing because they assert the no-API-key behaviour and had suddenly found a
 * key — which was the visible half.
 *
 * <p>The invisible half was worse: with a bot token in scope, a Spring context would have started a
 * live Telegram poller.
 *
 * <p>Telegram allows one poller per token, so every {@code ./mvnw test} would have quietly taken the
 * token from whichever machine owns alert delivery, and that machine would have answered nothing
 * while appearing healthy. Nothing in the suite would have reported it.
 */
class TestsDoNotReadRealSecretsTest extends BaseIT {

	@Value("${TELEGRAM_BOT_TOKEN:}")
	private String botToken;

	@Value("${FINNHUB_API_KEY:}")
	private String marketKey;

	@Value("${MONGO_URI:}")
	private String mongoUri;

	@Autowired(required = false)
	private PollerSupervisorService supervisor;

	@Test
	@DisplayName("no real bot token is in scope, so no test run can poll the live bot")
	void noBotTokenIsVisible() {
		assertThat(this.botToken)
				.as("a test run holding the real bot token takes it from the machine that owns alerts")
				.isEmpty();
	}

	@Test
	@DisplayName("no market API key is in scope, so the suite cannot reach the live API")
	void noMarketKeyIsVisible() {
		// Also what keeps the suite hermetic: with a key present these tests make real HTTP calls,
		// so a green build would depend on a third party being up.
		assertThat(this.marketKey).isEmpty();
	}

	@Test
	@DisplayName("the database in scope is local, never a hosted cluster")
	void noHostedDatabaseIsVisible() {
		// Unlike the other two this one is deliberately present: the dev profile declares it in a
		// tracked file because a localhost URI has no password and is not a secret. What must
		// never be in scope is a cluster a test could write to.
		assertThat(this.mongoUri).doesNotContain("mongodb+srv://");
		assertThat(!StringUtils.hasLength(this.mongoUri) || this.mongoUri.contains("localhost"))
				.as("a test run must not be able to reach anything but a local database, got: %s",
						this.mongoUri)
				.isTrue();
	}
}
