package capital.scalable.agent.console;

import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import java.time.LocalTime;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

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
		return get(CONSOLE_PORT, "/console/api/calendar" + query, false).body();
	}

	@Test
	@DisplayName("a day with a stored report lists it by name with its time and estimate, and counts it in the month")
	void listsTheDaysReports() throws Exception {
		String shown = page("?month=" + this.month + "&day=" + this.month.atDay(14));

		assertThat(shown).contains("Calco Inc.", "CALX", "after the close", "\"estimate\":\"1.50\"", "USD", "Scheduled",
				"\"reportsInMonth\":1", "\"daysInMonth\":1", "\"isin\":\"" + ISIN + "\"");
	}

	@Test
	@DisplayName("a day with no report says so in words, and a bad month falls back to the current one")
	void quietDayAndBadMonth() throws Exception {
		assertThat(page("?month=" + this.month + "&day=" + this.month.atDay(3)))
				.contains("\"selected\":\"" + this.month.atDay(3) + "\"", "\"rows\":[],\"notes\":[]");
		assertThat(page("?month=nonsense&day=also-nonsense")).contains("\"month\":\"" + YearMonth.now(ZoneOffset.UTC));
	}

	@Test
	@DisplayName("a reminder added for a day shows on that day, and can be stopped")
	void reminderOnTheDay() throws Exception {
		String day = this.month.atDay(20).toString();
		this.mongo.getCollection("reminders").deleteMany(new Document());

		form(CONSOLE_PORT, "/console/calendar/reminder", Map.of("date", day, "time", "08:30",
				"text", "Check Calco guidance", "_csrf", csrf("/console/api/me")));
		String shown = page("?month=" + this.month + "&day=" + day);

		assertThat(shown).contains("Check Calco guidance", "08:30", "Will remind you", "\"stoppable\":true");
		assertThat(page("?month=" + this.month)).contains("\"reminders\":1");
	}

	@Test
	@DisplayName("a day or time that is none is refused in words, and nothing is added")
	void badDayIsRefused() throws Exception {
		assertThat(form(CONSOLE_PORT, "/console/calendar/reminder", Map.of("date", "someday", "time", "08:30",
				"text", "Lost", "_csrf", csrf("/console/api/me"))).body()).contains("Nothing was added");
	}

	@ParameterizedTest
	@CsvSource({ ",PENDING,true", "1,SPENT,false", ",CANCELLED,false" })
	@DisplayName("a reminder already sent for a report still stands on that report's day, repeating, finished or stopped")
	void sentReminderStaysOnItsDay(Integer limit, ReminderState state, boolean stoppable) throws Exception {
		this.mongo.getCollection("reminders").deleteMany(new Document());
		this.mongo.save(new ReminderEntity(null, ISIN, "Look at Calco", AnchorKind.BEFORE_EARNINGS, null, 1,
				LocalTime.of(8, 0), limit, 1, this.month.atDay(14), null, state, Instant.now(), "test", null, null));

		assertThat(page("?month=" + this.month + "&day=" + this.month.atDay(14)))
				.contains("Look at Calco", "\"Sent\"", "\"stoppable\":" + stoppable);
	}
}
