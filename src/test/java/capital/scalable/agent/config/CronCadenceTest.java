package capital.scalable.agent.config;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CronCadenceTest {

	@Test
	@DisplayName("the gap between two firings is the cron's cadence")
	void gapIsTheCadence() {
		assertThat(CronCadence.of("0 */10 * * * *")).isEqualTo(Duration.ofMinutes(10));
		assertThat(CronCadence.of("0 * * * * *")).isEqualTo(Duration.ofMinutes(1));
		assertThat(CronCadence.of("0 0 * * * *")).isEqualTo(Duration.ofHours(1));
	}

	@Test
	@DisplayName("a weekday daytime cron reads its daytime gap, not the night before it")
	void weekdayGap() {
		assertThat(CronCadence.of("0 0/15 6-23 * * MON-FRI")).isEqualTo(Duration.ofMinutes(15));
	}

	@Test
	@DisplayName("a switched-off or broken cron has no cadence, and says so rather than failing")
	void offIsZero() {
		assertThat(CronCadence.of("-")).isZero();
		assertThat(CronCadence.of("not a cron")).isZero();
		assertThat(CronCadence.of(null)).isZero();
	}
}
