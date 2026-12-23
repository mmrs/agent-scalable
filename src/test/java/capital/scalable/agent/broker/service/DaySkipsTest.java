package capital.scalable.agent.broker.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DaySkipsTest {

	@Test
	@DisplayName("a failed record is left alone for the day and asked again the next")
	void aSkipLastsTheDay() {
		Clock clock = mock(Clock.class);
		when(clock.getZone()).thenReturn(ZoneOffset.UTC);
		when(clock.instant()).thenReturn(Instant.parse("2026-12-23T08:00:00Z"));
		DaySkips skips = new DaySkips(clock);
		skips.add("tx-1");
		assertThat(skips.contains("tx-1")).isTrue();
		assertThat(skips.size()).isEqualTo(1);

		when(clock.instant()).thenReturn(Instant.parse("2026-12-24T00:00:00Z"));
		assertThat(skips.contains("tx-1")).isFalse();
	}
}
