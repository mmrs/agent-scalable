package capital.scalable.agent.config;

import java.time.DayOfWeek;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.model.Granularity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The running period is a real constraint, not a documented one.
 *
 * <p>{@code Granularity} carries DAY, and binding accepted it: the notice then printed the day's
 * own figure twice — once as the day, once as a running total labelled with the raw ISO key,
 * because no label is written for that grouping.
 */
@DisplayName("the market-close notice refuses a running period the day already states")
class PnlNoticePropertiesTest {

	private static PnlNoticeProperties with(Granularity running) {
		return new PnlNoticeProperties(true, List.of(DayOfWeek.MONDAY), true, true,
				List.of(), running);
	}

	@Test
	@DisplayName("DAY is rejected at bind time, naming the key")
	void refusesDay() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with(Granularity.DAY))
				.withMessageContaining("agent.pnl-notice.running");
	}

	@Test
	@DisplayName("every longer period is accepted")
	void acceptsTheLongerPeriods() {
		for (Granularity running : List.of(Granularity.WEEK,
				Granularity.MONTH, Granularity.YEAR)) {
			assertThatCode(() -> with(running)).doesNotThrowAnyException();
			assertThat(with(running).running()).isEqualTo(running);
		}
	}

	@Test
	@DisplayName("DAY among the closes is rejected too, naming the key")
	void refusesDayAmongCloses() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new PnlNoticeProperties(true, List.of(DayOfWeek.MONDAY), true, true,
						List.of(Granularity.WEEK, Granularity.DAY), Granularity.MONTH))
				.withMessageContaining("agent.pnl-notice.closes");
	}
}
