package capital.scalable.agent.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Prod refuses to run against the wrong database, and says why.
 *
 * <p>The failure this closes is silent: Spring's Mongo default is localhost, so a prod launch that
 * forgot the environment variable would run production monitoring against the dev database and look
 * healthy doing it. Fail-closed at startup, like the token and the loopback bind.
 */
class ProdDatabaseGuardTest {

	@Test
	@DisplayName("no URI refuses startup, naming the variable to set")
	void missingUriRefuses() {
		// It said SPRING_MONGODB_URI, which nothing has bound since the property moved: the
		// message sent the operator to export a variable with no effect on the next launch.
		assertThatThrownBy(() -> new ProdDatabaseGuard(""))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("MONGO_URI");
	}

	@Test
	@DisplayName("a localhost URI refuses — that is what the dev profile is for")
	void localhostRefuses() {
		assertThatThrownBy(() -> new ProdDatabaseGuard("mongodb://localhost:27017/agent-scalable"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("dev profile");
		assertThatThrownBy(() -> new ProdDatabaseGuard("mongodb://127.0.0.1:27017/agent"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("a remote URI passes")
	void remoteUriPasses() {
		assertThatCode(() -> new ProdDatabaseGuard(
				"mongodb+srv://app:secret@cluster0.example.mongodb.net/agent"))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("the refusal never echoes the credential embedded in the URI")
	void refusalDoesNotLeakTheCredential() {
		// The password sits before the '@'; a guard that quoted the URI whole would put it in a
		// log the user later shares — the same rule as the Telegram and Finnhub clients.
		assertThatThrownBy(() -> new ProdDatabaseGuard("mongodb://app:hunter2@localhost:27017/x"))
				.hasMessageNotContaining("hunter2");
	}
}
