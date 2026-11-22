package capital.scalable.agent.platform.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Restarts the systemd user unit this process runs in, as {@code systemctl --user restart} would.
 *
 * <p>Only the unit named after the application: a development run from a terminal, or one inside
 * some other unit, has nothing to restart. The restart is queued, not waited for, as it stops this
 * process too; systemd starts the published jar again, so nothing is rebuilt.
 */
@Slf4j
@Service
public class ServiceRestartService {

	private static final Path CGROUP = Path.of("/proc/self/cgroup");

	private static final Pattern UNIT = Pattern.compile("[A-Za-z0-9._-]+\\.service");

	/** An exit status above this is a process ended by a signal (128 + its number). */
	private static final int SIGNALLED = 128;

	/** systemctl only queues the job, so it answers at once; this bounds a hung bus. */
	private static final Duration ANSWER = Duration.ofSeconds(10);

	private final Optional<String> unit;

	@Autowired
	public ServiceRestartService(@Value("${spring.application.name}") String application) {
		this(application, CGROUP);
	}

	/** @param cgroup overridable so a test can lay out a process's cgroup instead of being one */
	ServiceRestartService(String application, Path cgroup) {
		this.unit = unitOf(read(cgroup)).filter((application + ".service")::equals);
	}

	/** The unit that restarts, while this process runs in it as a user service. */
	public Optional<String> unit() {
		return this.unit;
	}

	/** Queues the restart; false when there is no unit or systemctl refused. */
	public boolean restart() {
		if (this.unit.isEmpty()) {
			return false;
		}
		try {
			Process process = new ProcessBuilder("systemctl", "--user", "restart", "--no-block",
					this.unit.get()).redirectErrorStream(true)
					.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
			if (!process.waitFor(ANSWER.toSeconds(), TimeUnit.SECONDS)) {
				process.destroyForcibly();
				log.warn("systemctl did not answer the restart of {}", this.unit.get());
				return false;
			}
			int exit = process.exitValue();
			// Past 128 systemctl was stopped by a signal: it runs in this unit, so the stop it
			// queued reached it first. That is the restart starting, not a refusal.
			if (exit != 0 && exit <= SIGNALLED) {
				log.warn("systemctl refused the restart of {}: exit {}", this.unit.get(), exit);
				return false;
			}
			log.info("Restart of {} queued from the console", this.unit.get());
			return true;
		}
		catch (IOException ex) {
			log.warn("systemctl could not be run: {}", ex.getMessage());
			return false;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	/** The service a cgroup v2 line names, when it sits under a user manager. */
	static Optional<String> unitOf(String cgroup) {
		for (String line : cgroup.lines().toList()) {
			String path = line.substring(line.lastIndexOf(':') + 1);
			if (!path.contains("/user@")) {
				continue;
			}
			String last = path.substring(path.lastIndexOf('/') + 1);
			if (UNIT.matcher(last).matches() && !last.startsWith("user@")) {
				return Optional.of(last);
			}
		}
		return Optional.empty();
	}

	private static String read(Path cgroup) {
		try {
			return Files.readString(cgroup);
		}
		catch (IOException | RuntimeException ex) {
			return "";
		}
	}
}
