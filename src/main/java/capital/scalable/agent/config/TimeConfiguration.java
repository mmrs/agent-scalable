package capital.scalable.agent.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one clock the application reads time from, and the one civil zone it presents time in.
 *
 * <p>The clock is UTC rather than the machine's zone, so a {@code LocalDateTime} taken from it is
 * UTC wall time — what the broker's timestamps already are, and what the trade cache stores.
 *
 * <p>A system-zone clock made those two silently incomparable: {@code now() - window} came out an
 * offset away from the window configured, and the trade refetch asked the broker for one hour
 * where three were set.
 *
 * <p>Nothing about an instant needs a zone, which is why most of the application only ever calls
 * {@code instant()}. Dates and times shown to a person do need one, and take {@link #localZone}
 * explicitly instead of inheriting whatever zone the clock happened to carry.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfiguration {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	/**
	 * The zone civil dates are read in: report stamps, the usage day, "today's" earnings.
	 *
	 * <p>Taken from {@code agent.market-hours.zone} rather than a second property of its own. The
	 * agent has one civil zone, and two that could disagree is a bug waiting for the day they do.
	 */
	@Bean
	ZoneId localZone(AgentProperties properties) {
		return ZoneId.of(properties.marketHours().zone());
	}
}
