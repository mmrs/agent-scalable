package capital.scalable.agent.portfolio.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.RetryPolicy;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.beans.factory.InitializingBean;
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

	/**
	 * Whether the user may ask for the read-only sign-in to be started and its link handed back
	 * (`broker_sign_in_read_only`). The user finishes it with their own credentials and MFA.
	 * Every other `login` stays denied above.
	 */
	private static final boolean READ_ONLY_SIGN_IN = true;

	@Bean
	CommandGuard commandGuard() {
		return new CommandGuard(DENIED, ALLOWED, READ_ONLY_SIGN_IN);
	}

	/** A fixture run reads its recorded trades through the offline client; production reads the store. */
	@Bean
	InitializingBean fixtureLedgerReader(TradeNormaliserService trades, ScClient client) {
		return () -> trades.readsFixturesWith(client.isOffline() ? client : null);
	}

	/** Uncached: only the session ingest asks, on its own cadence, and stores the answer. */
	@Bean
	SessionModeDetectorService sessionModeDetector(SessionFileModeService sessionFile) {
		return new SessionModeDetectorService(sessionFile);
	}

	/**
	 * The one reader of the session file, shared by the mode badge and the session-expiry
	 * reminder. Empty switches it off, which is what a machine with no CLI already sees.
	 */
	@Bean
	SessionFileModeService sessionFileReader(
			@Value("${agent.broker.session-file}") String sessionFile) {
		return sessionFile.isBlank() ? SessionFileModeService.disabled()
				: new SessionFileModeService(Path.of(sessionFile));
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
			@Value("${agent.broker.sign-in.link-wait}") Duration signInLinkWait,
			@Value("${agent.broker.sign-in.timeout}") Duration signInTimeout,
			UsageRecorderService usage) {
		ScClient client = FixtureRun.isFixtureRun(fixtures)
				? ScClient.offline(guard, Path.of(fixtures))
				: ScClient.live(executable, guard, timeout);
		// Counted where the call happens, not at each call site.
		client.retryWith(new RetryPolicy(retryAttempts, retryBackoff, retryMultiplier));
		client.signInWith(signInLinkWait, signInTimeout);
		client.recordUsageWith((command, offline) -> usage.record(
				UsageKind.CLI, command,
				Boolean.TRUE.equals(offline) ? "fixture" : "live"));
		return client;
	}

}
