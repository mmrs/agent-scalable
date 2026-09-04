package capital.scalable.agent.portfolio.config;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.RetryPolicy;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.CachedSessionModeService;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the broker path.
 *
 * <p>The allow and deny lists are supplied here rather than discovered, so the reachable broker
 * surface is visible in one place and reviewable as a whole. The deny list is not derived from the
 * allow list, and neither is derived from what the code happens to call.
 */
@Configuration(proxyBeanMethods = false)
public class PortfolioConfiguration {

	/** Commands that may never run. Checked first, and independently of the allow list. */
	private static final List<String> DENIED = List.of(
			"login", "logout", "installation-code",
			"broker trade", "broker trade buy", "broker trade sell", "broker trade cancel",
			"broker watchlist add", "broker watchlist remove",
			"broker price-alerts add", "broker price-alerts remove",
			"broker savings-plans add", "broker savings-plans remove");

	/** The entire reachable broker surface. Every entry is a read. */
	private static final List<String> ALLOWED = List.of(
			"capabilities", "whoami", "broker overview", "broker holdings",
			"broker watchlist", "broker quote", "broker transactions",
			"broker transaction details",
			"broker cash-breakdown", "broker chart");

	@Bean
	CommandGuard commandGuard() {
		return new CommandGuard(DENIED, ALLOWED);
	}

	/**
	 * Cached: a snapshot already costs one broker call for the holdings, and re-detecting the
	 * mode every time would double that against a rate-limited API.
	 */
	@Bean
	SessionModeDetectorService sessionModeDetector(
			@Value("${agent.broker.session-mode-ttl}") Duration ttl,
			@Value("${agent.broker.session-file}") String sessionFile,
			Clock clock) {
		SessionFileModeService declared = sessionFile.isBlank() ? SessionFileModeService.disabled()
				: new SessionFileModeService(Path.of(sessionFile));
		return new CachedSessionModeService(new SessionModeDetectorService(declared), ttl, clock);
	}

	/**
	 * @param fixtures when set, no process is ever created and recorded envelopes are read instead
	 */
	@Bean
	ScClient scClient(CommandGuard guard,
			@Value("${agent.broker.executable}") String executable,
			@Value("${agent.broker.timeout}") Duration timeout,
			@Value("${agent.broker.fixtures:}") String fixtures,
			@Value("${agent.broker.retry-attempts}") int retryAttempts,
			@Value("${agent.broker.retry-backoff}") Duration retryBackoff,
			@Value("${agent.broker.retry-multiplier}") int retryMultiplier,
			UsageRecorderService usage) {
		ScClient client = FixtureRun.isFixtureRun(fixtures)
				? ScClient.offline(guard, Path.of(fixtures))
				: ScClient.live(executable, guard, timeout);
		// Counted where the call happens, not at each call site.
		client.retryWith(new RetryPolicy(retryAttempts, retryBackoff, retryMultiplier));
		client.recordUsageWith((command, offline) -> usage.record(
				UsageKind.CLI, command,
				Boolean.TRUE.equals(offline) ? "fixture" : "live"));
		return client;
	}

}
