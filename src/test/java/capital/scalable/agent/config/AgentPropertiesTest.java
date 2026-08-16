package capital.scalable.agent.config;

import java.math.BigDecimal;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Python loader this replaces refuses to default anything: "a missing value fails loudly at
 * load, never substitutes something plausible". Spring's relaxed binding does not behave that way
 * on its own, so these tests are what hold the line.
 */
class AgentPropertiesTest {

	private static final String[] COMPLETE = {
			"agent.verdict.sell-profit-pct=7.0",
			"agent.verdict.buy-dip-pct=-10.0",
			"agent.verdict.min-abs-gain=50.0",
			"agent.verdict.sell-realert-up-pct=0.7",
			"agent.verdict.sell-realert-down-pct=0.5",
			"agent.verdict.buy-realert-up-pct=1.5",
			"agent.verdict.buy-realert-down-pct=3.0",
			"agent.monitor.interval=1m",
			"agent.monitor.rate-limit-cool-off=15m",
			"agent.usage.retention=90d",
			"agent.reports.max-news-per-instrument=2",
			"agent.reports.journal-retention=365d",
			"agent.reports.watchlist-day-change=false",
			"agent.watch.enabled=true",
			"agent.watch.up-percent=5.0",
			"agent.watch.down-percent=3.0",
			"agent.market-hours.zone=Europe/Berlin",
			"agent.market-hours.open=07:30",
			"agent.market-hours.close=23:00",
			"agent.market-hours.days=MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY",
			"agent.reports.output-dir=output",
			"agent.reports.portfolio-filename=yyyyMMdd',- Brief.html'",
			"agent.reports.pnl-filename=yyyyMMdd',- PnL.html'",
			"agent.reports.market-filename=yyyyMMdd',- Market.html'",
	};

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations
					.of(ConfigurationPropertiesAutoConfiguration.class))
			.withUserConfiguration(EnableAgentProperties.class);

	private static String[] without(String property) {
		return Arrays.stream(COMPLETE)
				.filter(entry -> !entry.startsWith(property + "="))
				.toArray(String[]::new);
	}

	@Test
	@DisplayName("a complete configuration binds")
	void completeConfigurationBinds() {
		this.runner.withPropertyValues(COMPLETE).run(context -> {
			assertThat(context).hasNotFailed();
			AgentProperties properties = context.getBean(AgentProperties.class);
			assertThat(properties.verdict().sellProfitPct()).isEqualByComparingTo("7.0");
			assertThat(properties.verdict().buyDipPct()).isEqualByComparingTo("-10.0");
			assertThat(properties.marketHours().days()).hasSize(5);
		});
	}

	@Test
	@DisplayName("a missing threshold fails startup and names the property")
	void missingThresholdFailsStartup() {
		this.runner.withPropertyValues(without("agent.verdict.sell-profit-pct")).run(context -> {
			assertThat(context).hasFailed();
			// Spring reports the offending property in the cause chain rather than the top-level
			// message, and prints the whole chain on a startup failure — so that is where an
			// operator actually reads it.
			assertThat(context.getStartupFailure())
					.hasStackTraceContaining("sell-profit-pct")
					.hasStackTraceContaining("never defaulted in code");
		});
	}

	@Test
	@DisplayName("no threshold is silently defaulted — every one of them is required")
	void everyThresholdIsRequired() {
		for (String entry : COMPLETE) {
			String property = entry.substring(0, entry.indexOf('='));
			this.runner.withPropertyValues(without(property)).run(context -> assertThat(context)
					.as("removing %s should have failed startup", property)
					.hasFailed());
		}
	}

	@Test
	@DisplayName("a zero threshold is a real value, not treated as absent")
	void zeroIsAValue() {
		this.runner.withPropertyValues(without("agent.verdict.min-abs-gain"))
				.withPropertyValues("agent.verdict.min-abs-gain=0")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context.getBean(AgentProperties.class).verdict().minAbsGain())
							.isEqualByComparingTo(BigDecimal.ZERO);
				});
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties(AgentProperties.class)
	static class EnableAgentProperties {
	}
}
