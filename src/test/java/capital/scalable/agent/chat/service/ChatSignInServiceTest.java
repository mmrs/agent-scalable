package capital.scalable.agent.chat.service;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.schedule.service.SessionExpiryService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What {@code /login} says when it starts, and what the chat is told when the user is done. */
class ChatSignInServiceTest {

	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-10-10T10:05:00Z"), ZoneOffset.UTC);

	private static final SessionExpiryService EXPIRY = new SessionExpiryService(
			Duration.ofDays(7), Duration.ofHours(24), ZoneId.of("Europe/Berlin"));

	private static ChatSignInService service(ScClient client, SessionMode mode) {
		SessionModeDetectorService modes = mock(SessionModeDetectorService.class);
		when(modes.detect(any())).thenReturn(
				new SessionModeDetectorService.Status(mode, "someone", "test"));
		return new ChatSignInService(client, modes, mock(AlertDeliveryService.class), EXPIRY,
				CLOCK, Duration.ofMinutes(15));
	}

	private static ScClient offline() {
		return ScClient.offline(new CommandGuard(List.of("login"), List.of("whoami"), true),
				Path.of("tests", "fixtures").toAbsolutePath().normalize());
	}

	@Test
	@DisplayName("a finished READ-ONLY sign-in is confirmed with the next due date")
	void readOnlyIsConfirmed() {
		String outcome = service(offline(), SessionMode.READ_ONLY)
				.outcome(new ScClient.SignInEnd(false, 0));

		// 17.10 10:05 UTC is 12:05 in Berlin.
		assertThat(outcome).contains("✅", "READ-ONLY", "Sat 17.10 12:05");
	}

	@Test
	@DisplayName("every ending is handed on with the message the chat was sent, a failure included")
	void everyEndingIsHandedOn() {
		ChatSignInService service = service(offline(), SessionMode.READ_ONLY);
		List<String> told = new ArrayList<>();
		service.afterSignIn((end, message) -> told.add(message));

		service.finished(new ScClient.SignInEnd(true, null));
		service.finished(new ScClient.SignInEnd(false, 1));
		service.finished(new ScClient.SignInEnd(false, 0));

		assertThat(told).hasSize(3);
		assertThat(told.get(0)).contains("timed out");
		assertThat(told.get(1)).contains("exit code 1");
		assertThat(told.get(2)).contains("READ-ONLY");
	}

	@Test
	@DisplayName("any other mode is reported and goes no further")
	void otherModeIsReported() {
		String outcome = service(offline(), SessionMode.READ_WRITE)
				.outcome(new ScClient.SignInEnd(false, 0));

		assertThat(outcome).contains("⚠️", "not READ-ONLY").doesNotContain("✅");
	}

	@Test
	@DisplayName("a timeout and a failed exit each say nothing changed and offer /login")
	void timeoutAndFailureSayNothingChanged() {
		ChatSignInService service = service(offline(), SessionMode.READ_ONLY);

		assertThat(service.outcome(new ScClient.SignInEnd(true, null)))
				.contains("timed out", "nothing changed", "/login");
		assertThat(service.outcome(new ScClient.SignInEnd(false, 3)))
				.contains("exit code 3", "nothing changed", "/login");
	}

	@Test
	@DisplayName("a fixture run cannot start a sign-in and says why")
	void fixtureRunSaysWhy() {
		assertThat(service(offline(), SessionMode.READ_ONLY).start())
				.startsWith("Couldn't start the sign-in").contains("fixture");
	}

	@Test
	@DisplayName("a started sign-in replies with the link, the code line and the wait")
	void startedSignInGivesTheLink(@TempDir Path dir) throws IOException {
		Path cli = dir.resolve("sc-sign-in");
		Files.writeString(cli, "#!/bin/sh\n"
				+ "echo 'Open this URL:'\n"
				+ "echo 'https://example.test/activate?user_code=AB-CD'\n"
				+ "echo 'Verify the code AB-CD in your browser.'\n"
				+ "sleep 5\n");
		Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(cli.toString(),
				new CommandGuard(List.of("login"), List.of("whoami"), true), Duration.ofSeconds(5));
		client.signInWith(Duration.ofSeconds(5), Duration.ofSeconds(10));

		String reply = service(client, SessionMode.READ_ONLY).start();

		assertThat(reply).contains("https://example.test/activate?user_code=AB-CD",
				"Verify the code AB-CD", "15 minutes");
	}

	@Test
	@DisplayName("a sign-in that ends at once is still told as begun before it is told as ended")
	void begunComesBeforeTheEnd(@TempDir Path dir) throws Exception {
		Path cli = dir.resolve("sc-ends");
		Files.writeString(cli, "#!/bin/sh\nexit 3\n");
		Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rwxr-xr-x"));
		ScClient client = ScClient.live(cli.toString(),
				new CommandGuard(List.of("login"), List.of("whoami"), true), Duration.ofSeconds(5));
		client.signInWith(Duration.ofSeconds(5), Duration.ofSeconds(10));
		ChatSignInService service = service(client, SessionMode.READ_ONLY);
		BlockingQueue<String> told = new LinkedBlockingQueue<>();
		service.afterSignIn((end, message) -> told.add("ended"));

		service.start(() -> told.add("begun"));

		assertThat(told.poll(10, TimeUnit.SECONDS)).isEqualTo("begun");
		assertThat(told.poll(10, TimeUnit.SECONDS)).isEqualTo("ended");
	}

	@Test
	@DisplayName("a sign-in that cannot start is never told as begun")
	void refusedIsNotBegun() {
		AtomicBoolean begun = new AtomicBoolean();

		service(offline(), SessionMode.READ_ONLY).start(() -> begun.set(true));

		assertThat(begun).isFalse();
	}
}
