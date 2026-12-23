package capital.scalable.agent.broker.client;

import java.util.concurrent.atomic.AtomicInteger;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The subprocess path, which the rest of the suite never takes.
 *
 * <p>Every other test builds {@link ScClient#offline}, so {@code execute} — the method that starts a
 * process, reads its output and decides whether the envelope is data or a failure — had never run.
 *
 * <p>An entirely green suite therefore said nothing about whether the client works against a real
 * CLI, which is the only mode it runs in on the machine this monitors.
 *
 * <p>The executable is a constructor parameter, so a script written to a temp directory exercises
 * the whole path with nothing at stake. The command guard is the real one: a refusal still happens
 * before any process exists, which the last case here asserts.
 */
class ScClientLivePathTest {

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings"));

	/** A stand-in CLI that prints exactly what the test wants and exits how it says. */
	private static String script(Path dir, String name, String stdout, int exitCode)
			throws IOException {
		Path file = dir.resolve(name);
		Files.writeString(file, "#!/bin/sh\ncat <<'JSON'\n" + stdout + "\nJSON\nexit " + exitCode + "\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	@Test
	@DisplayName("a successful envelope is unwrapped to its data")
	void successfulEnvelopeIsUnwrapped(@TempDir Path dir) throws IOException {
		String cli = script(dir, "sc-ok",
				"{\"ok\": true, \"command\": \"whoami\", \"data\": {\"subject\": \"someone\"}}", 0);

		JsonNode data = ScClient.live(cli, GUARD, Duration.ofSeconds(5)).run("whoami", Map.of());

		assertThat(data.get("subject").asString()).isEqualTo("someone");
	}

	@Test
	@DisplayName("a failure envelope is not mistaken for data")
	void failureEnvelopeIsRejected(@TempDir Path dir) throws IOException {
		// Exit code 0 with ok=false is the case worth pinning: failure is decided by the envelope,
		// never by how the process exited.
		String cli = script(dir, "sc-fail",
				"{\"ok\": false, \"command\": \"whoami\", \"error\": {\"message\": \"nope\"}}", 0);

		assertThatThrownBy(() -> ScClient.live(cli, GUARD, Duration.ofSeconds(5)).run("whoami"))
				.isInstanceOf(BrokerException.class);
	}

	@Test
	@DisplayName("output that is not JSON is a clear error, not a parse crash")
	void nonJsonOutputIsExplained(@TempDir Path dir) throws IOException {
		String cli = script(dir, "sc-garbage", "not json at all", 0);

		assertThatThrownBy(() -> ScClient.live(cli, GUARD, Duration.ofSeconds(5)).run("whoami"))
				.isInstanceOf(BrokerException.class);
	}

	@Test
	@DisplayName("a missing binary names itself and says how to install it")
	void missingBinaryIsExplained() {
		assertThatThrownBy(() ->
				ScClient.live("/nonexistent/sc", GUARD, Duration.ofSeconds(5)).run("whoami"))
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("/nonexistent/sc")
				.hasMessageContaining("not on PATH");
	}

	@Test
	@DisplayName("a refusal happens before any process exists, on the live client too")
	void refusalPrecedesTheProcess(@TempDir Path dir) throws IOException {
		// The guard is checked first, so a denied command cannot reach a subprocess even when the
		// binary is real and runnable. Pointing at a script that would succeed makes the assertion
		// about the guard rather than about the binary being absent.
		String cli = script(dir, "sc-would-work", "{\"ok\": true, \"command\": \"x\", \"data\": {}}", 0);

		assertThatThrownBy(() -> ScClient.live(cli, GUARD, Duration.ofSeconds(5)).run("broker trade"))
				.isInstanceOf(RuntimeException.class);
	}

	@Test
	@DisplayName("a hung sc is killed by the timeout instead of blocking the thread forever")
	void hungProcessIsKilledOnTimeout(@TempDir Path dir) throws IOException {
		// The old path read stdout before waitFor, so a wedged `sc` holding stdout open blocked
		// the scheduler thread forever and the timeout could never fire — monitoring stopped with
		// no alarm, since the task never returned to raise one.
		Path file = dir.resolve("sc-hang");
		Files.writeString(file, "#!/bin/sh\nsleep 30\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));

		long start = System.nanoTime();
		assertThatThrownBy(() ->
				ScClient.live(file.toString(), GUARD, Duration.ofSeconds(1)).run("whoami"))
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("timed out");
		assertThat(Duration.ofNanos(System.nanoTime() - start))
				.as("the timeout must fire near its configured value, not after the hang resolves")
				.isLessThan(Duration.ofSeconds(10));
	}

	@Test
	@DisplayName("a stderr flood cannot deadlock the client against its own unread pipe")
	void stderrFloodDoesNotDeadlock(@TempDir Path dir) throws IOException {
		// More than the 64KB pipe buffer: with stderr unread on a pipe, the process blocks
		// mid-write and never exits, and the client blocks reading a stdout that never closes.
		Path file = dir.resolve("sc-noisy");
		Files.writeString(file, "#!/bin/sh\n"
				+ "i=0; while [ $i -lt 4000 ]; do echo 'noise noise noise noise noise' >&2; i=$((i+1)); done\n"
				+ "echo '{\"ok\": true, \"command\": \"whoami\", \"data\": {\"subject\": \"someone\"}}'\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));

		JsonNode data = ScClient.live(file.toString(), GUARD, Duration.ofSeconds(10)).run("whoami");

		assertThat(data.get("subject").asString()).isEqualTo("someone");
	}

	/** A stand-in CLI that records its argv, prints a sign-in link and waits like the real one. */
	private static String signInScript(Path dir, Path argsFile) throws IOException {
		Path file = dir.resolve("sc-sign-in");
		Files.writeString(file, "#!/bin/sh\n"
				+ "echo \"$@\" > '" + argsFile + "'\n"
				+ "printf '\\033[1mSign in here:\\033[0m\\n'\n"
				+ "echo 'Open https://example.test/device?code=ABCD-1234 and approve in the app.'\n"
				+ "sleep 5\n");
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
		return file.toString();
	}

	private static ScClient signInClient(String cli, boolean enabled) {
		ScClient client = ScClient.live(cli,
				new CommandGuard(List.of("login", "logout"), List.of("whoami"), enabled),
				Duration.ofSeconds(5));
		client.signInWith(Duration.ofSeconds(5), Duration.ofSeconds(10));
		return client;
	}

	@Test
	@DisplayName("the sign-in runs exactly the read-only argv and returns the link it printed")
	void signInReturnsTheLink(@TempDir Path dir) throws IOException {
		Path args = dir.resolve("args");
		ScClient client = signInClient(signInScript(dir, args), true);

		ScClient.SignInStart start = client.startReadOnlySignIn();

		assertThat(Files.readString(args).strip()).isEqualTo("login --local-read-only");
		assertThat(start.link()).isEqualTo("https://example.test/device?code=ABCD-1234");
		assertThat(start.lines()).contains("Sign in here:");
		assertThat(start.waiting()).isTrue();
		assertThat(start.exitCode()).isNull();
	}

	@Test
	@DisplayName("a second sign-in while one waits is refused rather than raced")
	void oneSignInAtATime(@TempDir Path dir) throws IOException {
		ScClient client = signInClient(signInScript(dir, dir.resolve("args")), true);
		client.startReadOnlySignIn();

		assertThatThrownBy(client::startReadOnlySignIn)
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("already waiting");
	}

	@Test
	@DisplayName("with the guard off, the sign-in is refused before any process exists")
	void signInOffStartsNothing(@TempDir Path dir) throws IOException {
		Path args = dir.resolve("args");
		ScClient client = signInClient(signInScript(dir, args), false);

		assertThatThrownBy(client::startReadOnlySignIn)
				.isInstanceOf(CommandGuard.SupervisedCommandException.class);
		assertThat(args).doesNotExist();
	}

	@Test
	@DisplayName("a fixture client never starts a sign-in")
	void fixtureClientRefusesSignIn() {
		ScClient offline = ScClient.offline(
				new CommandGuard(List.of("login"), List.of("whoami"), true),
				Path.of("tests", "fixtures").toAbsolutePath().normalize());

		assertThatThrownBy(offline::startReadOnlySignIn)
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("fixture");
	}

	@Test
	@DisplayName("an unconfigured sign-in refuses to start instead of using a default")
	void unconfiguredSignInRefuses(@TempDir Path dir) throws IOException {
		Path args = dir.resolve("args");
		ScClient client = ScClient.live(signInScript(dir, args),
				new CommandGuard(List.of("login"), List.of("whoami"), true), Duration.ofSeconds(5));

		assertThatThrownBy(client::startReadOnlySignIn)
				.isInstanceOf(BrokerException.class)
				.hasMessageContaining("not configured");
		assertThat(args).doesNotExist();
	}

	@Test
	@DisplayName("a rate limit is told to whoever keeps the pause, and any other failure is not")
	void rateLimitIsTold(@TempDir Path dir) throws IOException {
		AtomicInteger told = new AtomicInteger();
		ScClient limited = ScClient.live(script(dir, "sc-limited", "{\"ok\": false, \"error\": "
				+ "{\"message\": \"rate limit reached\"}}", 0), GUARD, Duration.ofSeconds(5));
		limited.onRateLimit(told::incrementAndGet);
		assertThatThrownBy(() -> limited.run("whoami")).isInstanceOf(BrokerException.RateLimited.class);
		assertThat(told).hasValue(1);

		ScClient failing = ScClient.live(script(dir, "sc-failing", "not json", 0), GUARD, Duration.ofSeconds(5));
		failing.onRateLimit(told::incrementAndGet);
		assertThatThrownBy(() -> failing.run("whoami")).isInstanceOf(BrokerException.class);
		assertThat(told).hasValue(1);
	}
}
