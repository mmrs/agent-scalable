package capital.scalable.agent.portfolio.config;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.RetryPolicy;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.service.CachedSessionMode;
import capital.scalable.agent.broker.service.Normaliser;
import capital.scalable.agent.broker.service.SessionModeDetector;
import capital.scalable.agent.broker.service.SessionTerminator;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.engine.service.VerdictEngine;
import capital.scalable.agent.mcp.PortfolioTools;
import capital.scalable.agent.mcp.SessionTools;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.schedule.service.MonitoringCoverage;
import capital.scalable.agent.usage.UsageRecorder;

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
			"broker cash-breakdown", "broker chart");

	@Bean
	CommandGuard commandGuard() {
		return new CommandGuard(DENIED, ALLOWED);
	}

	@Bean
	Normaliser normaliser() {
		return new Normaliser();
	}

	/**
	 * Cached: a snapshot already costs one broker call for the holdings, and re-detecting the
	 * mode every time would double that against a rate-limited API.
	 */
	@Bean
	SessionModeDetector sessionModeDetector(
			@Value("${agent.broker.session-mode-ttl:5m}") Duration ttl,
			Clock clock) {
		return new CachedSessionMode(new SessionModeDetector(), ttl, clock);
	}

	/**
	 * @param fixtures when set, no process is ever created and recorded envelopes are read instead
	 */
	@Bean
	ScClient scClient(CommandGuard guard,
			@Value("${agent.broker.executable:sc}") String executable,
			@Value("${agent.broker.timeout:30s}") Duration timeout,
			@Value("${agent.broker.fixtures:}") String fixtures,
			UsageRecorder usage) {
		ScClient client = fixtures.isBlank()
				? ScClient.live(executable, guard, timeout)
				: ScClient.offline(guard, Path.of(fixtures));
		// Counted where the call happens, not at each call site.
		client.retryWith(new RetryPolicy(3, Duration.ofSeconds(2), 4));
		client.recordUsageWith((command, offline) -> usage.record(
				UsageRecorder.Kind.CLI, command,
				Boolean.TRUE.equals(offline) ? "fixture" : "live"));
		return client;
	}

	@Bean
	PortfolioService portfolioService(ScClient client, Normaliser normaliser, VerdictEngine engine,
			SessionModeDetector modes, AgentProperties properties, InstrumentSettings instruments,
			@Value("${agent.currency:EUR}") String currency) {
		return new PortfolioService(client, normaliser, engine, modes, properties, instruments,
				currency);
	}

	@Bean
	PortfolioTools portfolioTools(PortfolioService portfolio,
			MonitoringCoverage coverage,
			Clock clock, InstrumentSettings instruments) {
		return new PortfolioTools(portfolio, coverage, clock, instruments);
	}

	@Bean
	SessionTerminator sessionTerminator(@Value("${agent.broker.executable:sc}") String executable,
			@Value("${agent.broker.timeout:30s}") Duration timeout,
			UsageRecorder usage) {
		return new SessionTerminator(executable, timeout, usage);
	}

	@Bean
	SessionTools sessionTools(ScClient client, SessionModeDetector modes,
			SessionTerminator terminator) {
		return new SessionTools(client, modes, terminator);
	}

}
