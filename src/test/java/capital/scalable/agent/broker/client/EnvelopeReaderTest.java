package capital.scalable.agent.broker.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.exception.BrokerException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Every case here is a way the agent could have carried on with no data while believing it had
 * some.
 */
class EnvelopeReaderTest {

	private final EnvelopeReader reader = new EnvelopeReader();

	private static String failure(String code, String message) {
		return """
				{"ok": false, "command": "whoami",
				 "error": {"code": "%s", "message": "%s"}}""".formatted(code, message);
	}

	@Nested
	@DisplayName("the envelope decides, not the exit code")
	class EnvelopeWins {

		@Test
		@DisplayName("a failure at exit 0 is still a failure")
		void failureAtExitZero() {
			// Observed live: `sc whoami` returned exit 0 while reporting that the token could
			// not be refreshed. Trusting the exit code would have read that as success.
			assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami",
							failure("", "Token refresh requires a new login (OAuth 403 - invalid_grant)"),
							0));
		}

		@Test
		@DisplayName("a success at a non-zero exit is still a success")
		void successAtNonZeroExit() {
			JsonNode data = EnvelopeReaderTest.this.reader.read("whoami",
					"""
							{"ok": true, "command": "whoami", "data": {"name": "Someone"}}""", 30);
			assertThat(data.get("name").asString()).isEqualTo("Someone");
		}

		@Test
		@DisplayName("unparseable output is a failure even at exit 0")
		void unparseableIsFailure() {
			assertThatExceptionOfType(BrokerException.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami", "Segmentation fault", 0));
		}

		@Test
		@DisplayName("an envelope with no data yields an empty object, not null")
		void missingDataIsEmpty() {
			JsonNode data = EnvelopeReaderTest.this.reader.read("whoami",
					"""
							{"ok": true, "command": "whoami"}""", 0);
			assertThat(data).isNotNull();
			assertThat(data.isObject()).isTrue();
		}
	}

	@Nested
	@DisplayName("failures are mutually distinguishable")
	class Taxonomy {

		@ParameterizedTest
		@ValueSource(strings = {
				"no_session", "session_expired", "unauthorized", "token_expired", "auth_required" })
		@DisplayName("a session code becomes SessionExpired")
		void sessionCodes(String code) {
			assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami", failure(code, "nope"), 20));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"No active session. Run 'sc login'.",
				"Token refresh requires a new login (OAuth 403 - invalid_grant)",
				"401 Unauthorized" })
		@DisplayName("session failures are recognised from prose when no code is supplied")
		void sessionProse(String message) {
			assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami", failure("", message), 0));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"request 84012 failed upstream",
				"order value 1401.50 rejected",
				"took 4013ms and timed out" })
		@DisplayName("three digits inside a longer number are not a 401")
		void digitsInsideANumberAreNotA401(String message) {
			// "401" as a bare substring classified any error carrying those digits — a request
			// id, an amount — as an expired session, which is never retried and tells the user
			// to log in while the session is healthy.
			assertThatExceptionOfType(BrokerException.class).isThrownBy(() ->
							EnvelopeReaderTest.this.reader.read("whoami", failure("", message), 1))
					.isNotInstanceOf(BrokerException.SessionExpired.class);
		}

		@Test
		@DisplayName("an un-allow-listed installation is its own failure, not an expired session")
		void notAllowListed() {
			assertThatExceptionOfType(BrokerException.NotAllowListed.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("broker holdings",
							failure("not_allowlisted", "installation code required"), 20));
		}

		@Test
		@DisplayName("a rate limit is distinct, because the same call may work later")
		void rateLimited() {
			assertThatExceptionOfType(BrokerException.RateLimited.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("broker chart",
							failure("rate_limit_exceeded", "too many requests"), 30));
		}

		@Test
		@DisplayName("an unrecognised failure stays a plain failure rather than being guessed at")
		void unknownStaysGeneric() {
			assertThatExceptionOfType(BrokerException.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("broker holdings",
							failure("teapot", "something odd"), 1))
					.satisfies(ex -> assertThat(ex)
							.isNotInstanceOf(BrokerException.SessionExpired.class)
							.isNotInstanceOf(BrokerException.NotAllowListed.class)
							.isNotInstanceOf(BrokerException.RateLimited.class));
		}
	}

	@Nested
	@DisplayName("what the user is told")
	class Guidance {

		@Test
		@DisplayName("an expired session names the read-only login command and nothing else")
		void namesTheReadOnlyLogin() {
			assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami", failure("no_session", ""), 20))
					.satisfies(ex -> {
						assertThat(ex.getMessage()).contains("sc login --local-read-only");
						assertThat(ex.getMessage()).contains("supervised");
					});
		}

		@Test
		@DisplayName("allow-listing guidance names the step a human must take")
		void namesTheAllowListStep() {
			assertThatExceptionOfType(BrokerException.NotAllowListed.class).isThrownBy(() ->
					EnvelopeReaderTest.this.reader.read("whoami",
							failure("not_allowlisted", "nope"), 20))
					// The remedy is a toggle in the app, not an email to a beta programme: the
					// address, and the command that produced the code it wanted, are both gone.
					.satisfies(ex -> assertThat(ex.getMessage())
							.contains("Agentic Investing")
							.doesNotContain("cli.beta@scalable.capital"));
		}
	}
}
