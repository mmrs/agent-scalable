package capital.scalable.agent.broker.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Ends a broker session. The only thing in this application that can.
 *
 * <p>Kept out of {@link ScClient} on purpose: that client denies {@code logout} like every other
 * supervised command and must keep denying it. The narrowness is the safeguard — no scheduled cycle,
 * error handler or shutdown hook can reach a logout, because none of them holds a reference to this.
 *
 * <p>Mirrors the Python system's separation, where {@code session.py} is imported by the logout
 * subcommand and nothing else.
 *
 * <p>Every attempt is written down, in the log and in the durable usage journal. This is the one
 * action that costs the user access they have to re-establish in person, and it used to leave no
 * trace at all — so "how did my session end?" was unanswerable even with the whole log in hand.
 */
@Slf4j
@Service
public class SessionTerminatorService {

	private final String executable;

	private final Duration timeout;

	private final UsageRecorderService usage;

	// Written out rather than generated: Lombok cannot put @Value on a parameter it creates, and
	// these two come from configuration.
	public SessionTerminatorService(@Value("${agent.broker.executable:sc}") String executable,
			@Value("${agent.broker.timeout:30s}") Duration timeout, UsageRecorderService usage) {
		this.executable = executable;
		this.timeout = timeout;
		this.usage = usage;
	}

	/**
	 * What the CLI reported, and whether it succeeded.
	 *
	 * @param exitCode 0 on success; the CLI exits 0 whether or not a session existed
	 */
	public record Outcome(String output, int exitCode) {

		public boolean succeeded() {
			return this.exitCode == 0;
		}

		/** True when the CLI said there was nothing to end, which is not a failure. */
		public boolean hadNoSession() {
			String text = this.output.toLowerCase(Locale.ROOT);
			return text.contains("no active session") || text.contains("not logged in")
					|| text.contains("no session");
		}
	}

	/**
	 * @return what the CLI reported and how it exited
	 */
	public Outcome logout() {
		// Before the attempt, not after. A logout that times out or throws still ended a session
		// as far as the user is concerned, and a record written only on the happy path would miss
		// exactly the cases worth investigating.
		log.warn("Ending the broker session — the user will have to log in again themselves.");
		this.usage.record(UsageKind.CLI, "logout", "session");

		List<String> argv = List.of(this.executable, "logout");
		Process process;
		try {
			process = new ProcessBuilder(argv).redirectErrorStream(true).start();
		}
		catch (IOException ex) {
			throw new BrokerException("`" + this.executable + "` is not on PATH", ex);
		}
		try {
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			if (!process.waitFor(this.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				process.destroyForcibly();
				throw new BrokerException("`sc logout` timed out");
			}
			// The exit code is carried, not discarded. Reporting a session as ended after a
			// failed logout leaves the user believing it is closed while it is open — the
			// opposite of what the command is for. The port claimed success unconditionally.
			return new Outcome(output.strip(), process.exitValue());
		}
		catch (IOException ex) {
			throw new BrokerException("`sc logout` could not be read", ex);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BrokerException("`sc logout` was interrupted", ex);
		}
		finally {
			process.destroy();
		}
	}
}
