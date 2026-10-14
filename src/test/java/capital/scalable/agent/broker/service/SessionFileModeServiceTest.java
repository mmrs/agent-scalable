package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The class exists to take one string out of a file full of credentials, so the tests are about
 * what it returns and, just as much, what it must never return.
 */
class SessionFileModeServiceTest {

	@TempDir
	private Path directory;

	private Path write(String json) throws IOException {
		return Files.writeString(this.directory.resolve("session.json"), json);
	}

	@Test
	@DisplayName("the declared mode is read, lower-cased")
	void readsTheMode() throws IOException {
		Path file = write("""
				{"env": "prod", "mode": "LOCAL_READ_ONLY",
				 "session": {"access_token": "secret"}}""");

		assertThat(new SessionFileModeService(file).declaredMode()).isEqualTo("local_read_only");
	}

	@Test
	@DisplayName("nothing but the mode is ever returned")
	void returnsNothingElse() throws IOException {
		// The reason this class is allowed to open the file at all is that this is all it takes
		// out of it. A token reaching a caller would reach a badge, a log and an artifact.
		Path file = write("""
				{"mode": "local_read_only",
				 "session": {"access_token": "at", "refresh_token": "rt", "id_token": "it"}}""");

		assertThat(new SessionFileModeService(file).declaredMode())
				.doesNotContain("at", "rt", "it")
				.isEqualTo("local_read_only");
	}

	@Test
	@DisplayName("a missing file is no evidence, not an error")
	void missingFile() {
		assertThat(new SessionFileModeService(this.directory.resolve("absent.json")).declaredMode())
				.isEmpty();
	}

	@Test
	@DisplayName("malformed JSON is no evidence")
	void malformed() throws IOException {
		assertThat(new SessionFileModeService(write("not json at all")).declaredMode()).isEmpty();
	}

	@Test
	@DisplayName("a file without the key is no evidence")
	void noKey() throws IOException {
		assertThat(new SessionFileModeService(write("{\"env\": \"prod\"}")).declaredMode())
				.isEmpty();
	}

	@Test
	@DisplayName("a non-string mode is no evidence")
	void nonStringMode() throws IOException {
		assertThat(new SessionFileModeService(write("{\"mode\": 7}")).declaredMode()).isEmpty();
	}

	@Test
	@DisplayName("disabled never reads anything")
	void disabled() {
		assertThat(SessionFileModeService.disabled().declaredMode()).isEmpty();
		assertThat(SessionFileModeService.disabled().sessionFingerprint()).isEmpty();
	}

	/** A session file whose access token carries these claims, the way `sc` writes one. */
	private Path session(String claimsJson) throws IOException {
		Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
		String token = url.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8))
				+ "." + url.encodeToString(claimsJson.getBytes(StandardCharsets.UTF_8)) + ".sig";
		return write("{\"mode\": \"local_read_only\", \"session\": {\"access_token\": \""
				+ token + "\", \"refresh_token\": \"rt\"}}");
	}

	@Test
	@DisplayName("the fingerprint is stable across a refresh and new at the next sign-in")
	void fingerprintTracksTheSignIn() throws IOException {
		String first = new SessionFileModeService(session("""
				{"https://de.scalable.capital/session_id": "sess-1", "iat": 100, "exp": 1300}"""))
				.sessionFingerprint();
		String refreshed = new SessionFileModeService(session("""
				{"https://de.scalable.capital/session_id": "sess-1", "iat": 1200, "exp": 2400}"""))
				.sessionFingerprint();
		String next = new SessionFileModeService(session("""
				{"https://de.scalable.capital/session_id": "sess-2", "iat": 100, "exp": 1300}"""))
				.sessionFingerprint();

		assertThat(first).hasSize(64).isEqualTo(refreshed).isNotEqualTo(next);
	}

	@Test
	@DisplayName("the fingerprint carries neither the claim nor any token")
	void fingerprintRevealsNothing() throws IOException {
		String fingerprint = new SessionFileModeService(session("""
				{"https://de.scalable.capital/session_id": "sess-visible"}""")).sessionFingerprint();

		assertThat(fingerprint).doesNotContain("sess", "rt").matches("[0-9a-f]{64}");
	}

	@Test
	@DisplayName("no session, no claim, or a malformed token gives no fingerprint")
	void noFingerprintWithoutASession() throws IOException {
		assertThat(new SessionFileModeService(this.directory.resolve("absent.json"))
				.sessionFingerprint()).isEmpty();
		assertThat(new SessionFileModeService(session("{\"iat\": 100}")).sessionFingerprint())
				.isEmpty();
		assertThat(new SessionFileModeService(write(
				"{\"session\": {\"access_token\": \"not-a-jwt\"}}")).sessionFingerprint()).isEmpty();
		assertThat(new SessionFileModeService(write("not json at all")).sessionFingerprint())
				.isEmpty();
	}
}
