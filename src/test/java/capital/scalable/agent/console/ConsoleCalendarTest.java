package capital.scalable.agent.console;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import capital.scalable.agent.market.model.ReportTime;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the console's calendar shows a month of stored report dates and the chosen day's reports")
class ConsoleCalendarTest extends ConsoleIT {

	private static final String ISIN = "ZZ0000000055";

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private EarningsCalendarRepository calendar;

	private final YearMonth month = YearMonth.now(ZoneOffset.UTC).plusMonths(1);

	@BeforeEach
	void seedAndSignIn() throws Exception {
		clear();
		this.calendar.upsert(List.of(
				new EarningsCalendarRepository.Entry("CALX", ISIN, "Calco Inc.", this.month.atDay(14),
						new BigDecimal("1.50"), null, ReportTime.AFTER_CLOSE, "USD", Instant.now())));
		signIn();
	}

	@AfterEach
	void clear() {
		this.mongo.getCollection("earnings_calendar").deleteMany(new Document("isin", ISIN));
	}

	private String page(String query) throws Exception {
		return get(CONSOLE_PORT, "/console/calendar" + query, false).body();
	}

	@Test
	@DisplayName("a day with a stored report lists it by name with its time and estimate, and counts it in the month")
	void listsTheDaysReports() throws Exception {
		String shown = page("?month=" + this.month + "&day=" + this.month.atDay(14));

		assertThat(shown).contains("Earnings Calendar", "Calco Inc.", "CALX", "after the close", "EPS estimate",
				"1.50", "USD", "Scheduled", "1 report on 1 day");
		assertThat(shown).as("its row opens the instrument on the holdings page").contains("/console/holdings?isin=" + ISIN);
	}

	@Test
	@DisplayName("a day with no report says so in words, and a bad month falls back to the current one")
	void quietDayAndBadMonth() throws Exception {
		assertThat(page("?month=" + this.month + "&day=" + this.month.atDay(3)))
				.contains("No held or watched name reports on this day");
		assertThat(page("?month=nonsense&day=also-nonsense")).contains("Earnings Calendar")
				.doesNotContain("Whitelabel");
	}

	@Test
	@DisplayName("the drawer links to the page")
	void drawerLinks() throws Exception {
		assertThat(page("")).contains("/console/calendar");
	}
}
