package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
			assertThat(from("{\"name\": \"Erika Mustermann\"}").subject())
					.isEqualTo("Erika Mustermann");
		}
	}

	@Nested
	@DisplayName("when only the session file knows the scope")
	class Declared {

		@TempDir
		private Path directory;

		private SessionModeDetectorService.Status detectWith(String json) throws IOException {
			Path file = Files.writeString(this.directory.resolve("session.json"), json);
			return new SessionModeDetectorService(new SessionFileModeService(file))
					.detect(ScClient.offline(new CommandGuard(List.of(), List.of("whoami")),
							Path.of("tests", "fixtures").toAbsolutePath().normalize()));
		}

		@Test
		@DisplayName("a declared read-only session is badged READ_ONLY")
		void declaredReadOnly() throws IOException {
			// The shipped whoami fixture reports no scope, as every `sc` response does, so this
			// badge can only have come from the file.
			SessionModeDetectorService.Status status =
					detectWith("{\"mode\": \"local_read_only\"}");

			assertThat(status.session()).isEqualTo(SessionMode.READ_ONLY);
			assertThat(status.detail()).isEqualTo(SessionModeDetectorService.DECLARED_READ_ONLY);
		}

		@Test
		@DisplayName("the badge says the constraint is the CLI's, not the broker's")
		void detailNamesItsSource() throws IOException {
			// A READ-ONLY badge that reads as a broker guarantee would overstate what was checked:
			// the token is unchanged and it is the binary that refuses to write.
			assertThat(detectWith("{\"mode\": \"local_read_only\"}").detail())
					.contains("Not a broker-side scope");
		}

		@Test
		@DisplayName("an unrecognised mode stays UNKNOWN rather than guessing read-write")
		void unknownVocabularyStaysUnknown() throws IOException {
			// The write side of this vocabulary has never been observed. Badging READ-WRITE from a
			// guess would put a wrong claim on every artifact instead of an honest "not known".
			SessionModeDetectorService.Status status = detectWith("{\"mode\": \"full\"}");

			assertThat(status.session()).isEqualTo(SessionMode.UNKNOWN);
			assertThat(status.detail()).isEqualTo(SessionModeDetectorService.NO_SCOPE_REPORTED);
		}

		@Test
		@DisplayName("a mode naming a write verb is never read as read-only")
		void writeVerbVetoes() throws IOException {
			assertThat(detectWith("{\"mode\": \"read_only_plus_trade\"}").session())
					.isEqualTo(SessionMode.UNKNOWN);
		}

		@Test
		@DisplayName("an absent session file leaves the badge UNKNOWN")
		void absentFile() {
			SessionModeDetectorService.Status status =
					new SessionModeDetectorService(
							new SessionFileModeService(this.directory.resolve("absent.json")))
							.detect(ScClient.offline(new CommandGuard(List.of(), List.of("whoami")),
									Path.of("tests", "fixtures").toAbsolutePath().normalize()));

			assertThat(status.session()).isEqualTo(SessionMode.UNKNOWN);
		}

		@Test
		@DisplayName("the subject survives the file answering for the scope")
		void subjectSurvives() throws IOException {
			// 1.0.0 nests the person, and the flat probes missed it — every badge lost its name.
			assertThat(detectWith("{\"mode\": \"local_read_only\"}").subject())
					.isEqualTo("Fixture User");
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

	@Test
	@DisplayName("trading, buying, selling and moving money are write scopes, whatever they are spelled beside")
	void moneyMovingScopesWrite() throws Exception {
		SessionModeDetectorService detector = this.detector;
		ObjectMapper json = MAPPER;

		assertThat(detector.fromWhoami(json.readTree("{\"scopes\": [\"account:read\", \"trading\"]}"))
				.session()).isEqualTo(SessionMode.READ_WRITE);
		assertThat(detector.fromWhoami(json.readTree("{\"scopes\": [\"account:read\", \"securities:sell\"]}"))
				.session()).isEqualTo(SessionMode.READ_WRITE);
		assertThat(detector.fromWhoami(json.readTree("{\"mode\": \"read / trading only\"}"))
				.session()).isEqualTo(SessionMode.READ_WRITE);
		assertThat(detector.fromWhoami(json.readTree("{\"scopes\": [\"account:read\", \"quotes:read\"]}"))
				.session()).isEqualTo(SessionMode.READ_ONLY);
	}
}
