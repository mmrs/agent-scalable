package capital.scalable.agent.config;

import java.time.DayOfWeek;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.model.PnlReport;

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

	private static PnlNoticeProperties with(PnlReport.Granularity running) {
		return new PnlNoticeProperties(true, List.of(DayOfWeek.MONDAY), true, true,
				List.of(), running);
	}

	@Test
	@DisplayName("DAY is rejected at bind time, naming the key")
	void refusesDay() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> with(PnlReport.Granularity.DAY))
				.withMessageContaining("agent.pnl-notice.running");
	}

	@Test
	@DisplayName("every longer period is accepted")
	void acceptsTheLongerPeriods() {
		for (PnlReport.Granularity running : List.of(PnlReport.Granularity.WEEK,
				PnlReport.Granularity.MONTH, PnlReport.Granularity.YEAR)) {
			assertThatCode(() -> with(running)).doesNotThrowAnyException();
			assertThat(with(running).running()).isEqualTo(running);
		}
	}
}
