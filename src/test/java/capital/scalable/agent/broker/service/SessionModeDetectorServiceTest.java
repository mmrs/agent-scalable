package capital.scalable.agent.broker.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The badge produced here appears on every artifact the agent writes, so a wrong one is a claim
 * the user will reasonably rely on.
 */
class SessionModeDetectorServiceTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final SessionModeDetectorService detector = new SessionModeDetectorService();

	private SessionModeDetectorService.Status from(String json) {
		return this.detector.fromWhoami(MAPPER.readTree(json));
	}

	@Nested
	@DisplayName("when the CLI reports scope")
	class Reported {

		@ParameterizedTest
		@ValueSource(strings = { "readOnly", "read_only", "localReadOnly", "local_read_only" })
		@DisplayName("a read-only flag is honoured wherever it appears")
		void readOnlyFlag(String field) {
			assertThat(from("{\"%s\": true}".formatted(field)).session())
					.isEqualTo(SessionMode.READ_ONLY);
		}

		@Test
		@DisplayName("a false read-only flag means read-write, not unknown")
		void falseFlagIsReadWrite() {
			assertThat(from("{\"readOnly\": false}").session()).isEqualTo(SessionMode.READ_WRITE);
		}

		@Test
		@DisplayName("a nested flag is found")
		void nestedFlag() {
			assertThat(from("{\"session\": {\"readOnly\": true}}").session())
					.isEqualTo(SessionMode.READ_ONLY);
		}

		@Test
		@DisplayName("granted scopes containing a write verb mean read-write")
		void writableScopes() {
			assertThat(from("{\"scopes\": [\"read\", \"trade\"]}").session())
					.isEqualTo(SessionMode.READ_WRITE);
		}

		@Test
		@DisplayName("granted scopes with no write verb mean read-only")
		void readOnlyScopes() {
			assertThat(from("{\"scopes\": [\"read\", \"portfolio\"]}").session())
					.isEqualTo(SessionMode.READ_ONLY);
		}
	}

	@Nested
	@DisplayName("when the CLI says nothing about scope")
	class Silent {

		@Test
		@DisplayName("the answer is UNKNOWN, never READ_ONLY")
		void silenceIsUnknown() {
			// The whole point: nothing was verified, so nothing may be claimed.
			assertThat(from("{\"name\": \"Someone\", \"id\": \"abc\"}").session())
					.isEqualTo(SessionMode.UNKNOWN);
		}

		@Test
		@DisplayName("UNKNOWN explains that scope is unreported, not that a check failed")
		void unknownIsExplained() {
			// An amber badge that can never clear trains the eye to skip amber badges, so the
			// two causes must read differently.
			assertThat(from("{\"name\": \"Someone\"}").detail())
					.isEqualTo(SessionModeDetectorService.NO_SCOPE_REPORTED);
		}

		@Test
		@DisplayName("an empty payload is UNKNOWN rather than assumed safe")
		void emptyIsUnknown() {
			assertThat(from("{}").session()).isEqualTo(SessionMode.UNKNOWN);
		}

		@Test
		@DisplayName("the subject is still reported when it is present")
		void subjectSurvives() {
			assertThat(from("{\"name\": \"Test Person\"}").subject())
					.isEqualTo("Test Person");
		}
	}

	@Nested
	@DisplayName("when the call fails")
	class Failures {

		private ScClient offlineWithout(String... allowed) {
			return ScClient.offline(new CommandGuard(List.of(), List.of(allowed)),
					Path.of("tests", "fixtures").toAbsolutePath().normalize());
		}

		@Test
		@DisplayName("the real fixture resolves to a definite mode")
		void realFixtureResolves() {
			SessionModeDetectorService.Status status =
					SessionModeDetectorServiceTest.this.detector.detect(offlineWithout("whoami"));
			// Whatever the shipped fixture reports, it must never be silently READ_ONLY without
			// the payload actually saying so.
			assertThat(status.session()).isNotNull();
			if (status.session() == SessionMode.READ_ONLY) {
				assertThat(status.detail()).isNotEqualTo(SessionModeDetectorService.NO_SCOPE_REPORTED);
			}
		}

		@Test
		@DisplayName("a misconfigured allow-list is loud, not degraded into an amber badge")
		void misconfigurationPropagates() {
			// `whoami` missing from the allow-list is a configuration mistake, not a session
			// state. Swallowing it into UNKNOWN would leave a permanently amber badge whose real
			// cause is a typo — so it is allowed to escape.
			assertThatExceptionOfType(CommandGuard.ForbiddenCommandException.class)
					.isThrownBy(() -> SessionModeDetectorServiceTest.this.detector
							.detect(offlineWithout("broker holdings")));
		}

		@Test
		@DisplayName("a missing CLI gets its own badge, not the amber shrug")
		void missingBinaryIsNotInstalled() {
			// UNKNOWN says "could not determine", which invites a retry; a missing binary fails
			// identically until someone installs it, and the badge must say which of the two the
			// user is looking at. The enum constant existed and nothing could ever produce it.
			ScClient absent = ScClient.live("/nonexistent/sc",
					new CommandGuard(List.of(), List.of("whoami")),
					Duration.ofSeconds(5));

			SessionModeDetectorService.Status status =
					SessionModeDetectorServiceTest.this.detector.detect(absent);

			assertThat(status.session()).isEqualTo(SessionMode.NOT_INSTALLED);
			assertThat(status.detail()).contains("not on PATH");
		}

		@Test
		@DisplayName("a broker failure yields UNKNOWN, never READ_ONLY")
		void brokerFailureIsUnknown() {
			// The fixture directory is wrong, so the call fails at the broker boundary. A failure
			// to determine is not a determination of safety.
			ScClient broken = ScClient.offline(
					new CommandGuard(List.of(), List.of("whoami")),
					Path.of("tests", "no-such-fixtures").toAbsolutePath().normalize());

			SessionModeDetectorService.Status status =
					SessionModeDetectorServiceTest.this.detector.detect(broken);
			assertThat(status.session()).isEqualTo(SessionMode.UNKNOWN);
			assertThat(status.detail()).contains("could not determine");
		}
	}
}
