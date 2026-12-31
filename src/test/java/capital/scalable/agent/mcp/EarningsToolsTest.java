package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Entry;
import capital.scalable.agent.market.repository.EarningsCalendarRepository.Refresh;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.convention.TestBean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The earnings tools read the stored calendar and nothing else.
 *
 * <p>There is no API key on this machine, and neither tool cares: the key belongs to the sweep
 * that fills the store.
 *
 * <p>A question is answered from what the store holds or not at all. Asking the provider once per
 * followed symbol behind a 1100ms pacer times out before answering.
 *
 * <p>What is really under test is that three empty-looking states stay apart. "Nothing is
 * scheduled" is an answer, "never swept" is an admission, and "the range runs past what is stored"
 * is a third.
 *
 * <p>Collapsing any pair lets the agent state a confident "nothing reports next week" built from
 * no data at all.
 */
class EarningsToolsTest extends BaseIT {

	/** A fixture holding, so the seeded instrument table resolves it to a followed name. */
	private static final String SYMBOL = "NVDA";

	/** Midday, so the day is the same in UTC and in the market's zone. */
	private static final Instant NOW = Instant.parse("2026-07-30T12:00:00Z");

	@TestBean
	private Clock clock;

	@Autowired
	private EarningsTools tools;

	@Autowired
	private EarningsCalendarRepository calendar;

	static Clock clock() {
		return Clock.fixed(NOW, ZoneOffset.UTC);
	}

	private static LocalDate today() {
		return LocalDate.ofInstant(NOW, ZoneOffset.UTC);
	}

	private void sweptJustNow() {
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(SYMBOL), today().plusDays(300), List.of()));
	}

	private void seed(LocalDate date, String estimate, String actual) {
		this.calendar.upsert(List.of(new Entry(SYMBOL, "US67066G1040", "NVIDIA", date,
				new BigDecimal(estimate), actual == null ? null : new BigDecimal(actual),
				NOW)));
	}

	@Test
	@DisplayName("a calendar never swept reads as cold, never as nothing scheduled")
	void coldIsNotEmpty() {
		// The failure this prevents: answering "nothing reports next week" from a store that has
		// never been filled, which is a confident claim made from no data.
		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(null, null, null);

		assertThat(report.freshness()).isEqualTo("cold");
		assertThat(report.refreshedAt()).isNull();
		assertThat(report.reason())
				.contains("never been swept")
				// The affirmative claim the fresh-and-empty case makes. Cold must never make it —
				// the message may only mention it to deny it.
				.doesNotContain("No followed instrument is scheduled");
		assertThat(report.hits()).isEmpty();
	}

	@Test
	@DisplayName("a swept calendar with no reporters says so, and gives the refresh time")
	void nothingScheduledIsAnAnswer() {
		sweptJustNow();

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().toString(), today().plusDays(7).toString(), null);

		assertThat(report.freshness()).isEqualTo("fresh");
		assertThat(report.refreshedAt()).isNotNull();
		assertThat(report.reason()).contains("No followed instrument is scheduled");
	}

	@Test
	@DisplayName("a range spanning next week returns what is stored for it")
	void nextWeekIsAnswerable() {
		// The question that started this change, and one the tool could not express at all before:
		// it knew only today and tomorrow.
		sweptJustNow();
		seed(today().plusDays(9), "1.20", null);

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().plusDays(7).toString(), today().plusDays(13).toString(), null);

		assertThat(report.hits()).singleElement().satisfies(hit -> {
			assertThat(hit.ticker()).isEqualTo(SYMBOL);
			assertThat(hit.horizon()).isEqualTo("upcoming");
			assertThat(hit.reported()).as("a date says scheduled; only an actual says it happened")
					.isFalse();
		});
	}

	@Test
	@DisplayName("a stale calendar still answers, marked stale")
	void staleStillAnswers() {
		// Refusing would reintroduce exactly the failure this change removes.
		this.calendar.writeRefresh(new Refresh(NOW.minus(Duration.ofDays(3)), 87, 0,
				List.of(), List.of(SYMBOL), today().plusDays(300), List.of()));
		seed(today(), "1.20", "1.25");

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(null, null, null);

		assertThat(report.freshness()).isEqualTo("stale");
		assertThat(report.reason()).contains("may be out of date");
		assertThat(report.hits()).isNotEmpty();
	}

	@Test
	@DisplayName("the edge is what the sweep saw, not the horizon it asked for")
	void edgeComesFromWhatWasSeen() {
		// The provider stops publishing around nine months out. Taking the configured horizon as
		// the edge would answer "nothing scheduled" for months nobody can see into — which is the
		// claim this whole design exists to avoid making.
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(SYMBOL),
				today().plusDays(120), List.of()));

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().toString(), today().plusDays(280).toString(), null);

		assertThat(report.coveredTo())
				.as("the observed edge, well short of the 300-day horizon that was asked for")
				.isEqualTo(today().plusDays(120).toString());
		assertThat(report.reason()).contains("beyond the stored horizon");

		assertThat(this.tools.getEarningsCalendar(today().plusDays(200).toString(),
				today().plusDays(210).toString(), null).reason())
				.contains("whole range is beyond").doesNotContain("Nothing is scheduled");
	}

	@Test
	@DisplayName("a range inside what was seen names no edge")
	void insideTheEdgeNamesNothing() {
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(SYMBOL),
				today().plusDays(120), List.of()));

		assertThat(this.tools.getEarningsCalendar(today().toString(),
				today().plusDays(60).toString(), null).coveredTo()).isNull();
	}

	@Test
	@DisplayName("a backwards range is refused, naming the fault")
	void backwardsRangeIsRefused() {
		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().plusDays(5).toString(), today().toString(), null);

		assertThat(report.available()).isFalse();
		assertThat(report.reason()).contains("starts after it ends");
	}

	@Test
	@DisplayName("the old includeTomorrow shorthand still answers today and tomorrow")
	void includeTomorrowStillWorks() {
		// The chat model's standing prompt has seen the previous shape, and that failure would
		// land in a Telegram reply rather than anywhere anyone would see it.
		sweptJustNow();
		seed(today().plusDays(1), "1.20", null);

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(null, null, true);

		assertThat(report.to()).isEqualTo(today().plusDays(1).toString());
		assertThat(report.hits()).singleElement().satisfies(hit ->
				assertThat(hit.horizon()).isEqualTo("tomorrow"));
	}

	@Test
	@DisplayName("the last report is the most recent passed date, with its figures")
	void lastReportIsAnswered() {
		sweptJustNow();
		seed(today().minusDays(80), "1.00", "1.05");
		seed(today().minusDays(10), "1.10", "1.18");
		seed(today().plusDays(30), "1.30", null);

		EarningsTools.LastReport report = this.tools.getLastEarningsReport(SYMBOL);

		assertThat(report.held()).isTrue();
		assertThat(report.date()).isEqualTo(today().minusDays(10).toString());
		assertThat(report.epsActual()).isEqualTo("1.18");
		assertThat(report.earliestDateHeld()).isEqualTo(today().minusDays(80).toString());
	}

	@Test
	@DisplayName("a record that does not reach back says so, rather than claiming no report")
	void unheldLastReportIsNotAClaim() {
		// "We do not hold it" and "it has not reported" are different statements about the world,
		// and only one of them is ours to make.
		sweptJustNow();
		seed(today().plusDays(30), "1.30", null);

		EarningsTools.LastReport report = this.tools.getLastEarningsReport(SYMBOL);

		assertThat(report.held()).isFalse();
		assertThat(report.reason())
				.contains("reaches back")
				.doesNotContain("has not reported");
		assertThat(report.date()).isNull();
	}

	@Test
	@DisplayName("a symbol that is not followed is refused as such")
	void unfollowedSymbolIsRefused() {
		sweptJustNow();

		EarningsTools.LastReport report = this.tools.getLastEarningsReport("TSLA");

		assertThat(report.held()).isFalse();
		assertThat(report.reason()).contains("not a followed instrument");
	}

	@Test
	@DisplayName("no figure is ever supplied in place of one that is not held")
	void neverInventsAFigure() {
		sweptJustNow();
		seed(today().minusDays(2), "1.10", null);

		EarningsTools.LastReport report = this.tools.getLastEarningsReport(SYMBOL);

		assertThat(report.held()).isTrue();
		assertThat(report.epsActual())
				.as("a passed entry with no published actual reports no actual, not a stand-in")
				.isNull();
	}

	@Test
	@DisplayName("a name that is no longer followed is not listed as one")
	void unfollowedNameIsNotListed() {
		// Its stored past is kept — that is history — but this tool answers about followed
		// instruments, and a sold holding must not be presented as one.
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(SYMBOL), today().plusDays(300), List.of()));
		this.calendar.upsert(List.of(new Entry("CRM", "US79466L3024", "Salesforce",
				today().plusDays(3), new BigDecimal("3.3"), null, NOW)));
		seed(today().plusDays(3), "2.1", null);

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().toString(), today().plusDays(7).toString(), null);

		assertThat(report.hits()).extracting(EarningsTools.EarningsHit::ticker)
				.containsExactly(SYMBOL);
	}

	@Test
	@DisplayName("a range before the record says so rather than reporting nothing scheduled")
	void rangeBeforeTheRecordIsNotAClaim() {
		// The past counterpart of the horizon edge: answering "nothing scheduled" for 2025 from a
		// store that began in 2026 is a claim about days it was never able to speak for.
		sweptJustNow();
		seed(today(), "1.20", null);

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(
				today().minusDays(400).toString(), today().minusDays(300).toString(), null);

		assertThat(report.coveredFrom()).isEqualTo(today().toString());
		assertThat(report.reason())
				.contains("where the record begins")
				.doesNotContain("No followed instrument is scheduled");
	}

	@Test
	@DisplayName("an unrecorded follow list is unknown, not a denial")
	void unknownFollowListIsNotADenial() {
		// A marker written before the follow list was recorded carries none. Reading that as
		// "nothing is followed" would answer every question with an invented denial.
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(), today().plusDays(300), List.of()));

        EarningsTools.LastReport report = this.tools.getLastEarningsReport(SYMBOL);

		assertThat(report.held()).isFalse();
		assertThat(report.reason())
				.contains("has not recorded which instruments are followed")
				.doesNotContain("is not a followed instrument");
	}

	@Test
	@DisplayName("an unrecorded follow list does not hide real entries")
	void unknownFollowListDoesNotFilter() {
		this.calendar.writeRefresh(new Refresh(NOW, 87, 0, List.of(), List.of(), today().plusDays(300), List.of()));
		seed(today(), "1.20", null);

		assertThat(this.tools.getEarningsCalendar(null, null, null).hits()).hasSize(1);
	}

	@Test
	@DisplayName("a refused symbol says so, rather than blaming the record's reach")
	void refusedSymbolIsNamedAsSuch() {
		// This is what 6088.HK answered before: "the record reaches back to 2026-08-12, and its
		// last report is earlier than that" — an explanation invented for a symbol the provider
		// will not serve at all. Foxconn Interconnect is held, and had no coverage for that reason.
		this.calendar.writeRefresh(new Refresh(NOW, 83, 1, List.of("6088.HK"),
				List.of(SYMBOL, "6088.HK"), today().plusDays(300), List.of()));

		EarningsTools.LastReport report = this.tools.getLastEarningsReport("6088.HK");

		assertThat(report.held()).isFalse();
		assertThat(report.reason())
				.contains("refuses")
				.doesNotContain("reaches back");
	}

	@Test
	@DisplayName("a range answer names the symbols it could not cover")
	void rangeNamesUncoveredSymbols() {
		// Without this a refused name is indistinguishable from one checked and not reporting,
		// which is exactly why the cheaper day feed was rejected as a source.
		this.calendar.writeRefresh(new Refresh(NOW, 83, 1, List.of("SCWX.L"),
				List.of(SYMBOL, "SCWX.L"), today().plusDays(300), List.of()));
		seed(today(), "1.20", null);

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(null, null, null);

		assertThat(report.uncovered()).containsExactly("SCWX.L");
		assertThat(report.hits()).hasSize(1);
	}

	@Test
	@DisplayName("full coverage reports nothing uncovered")
	void fullCoverageIsEmpty() {
		sweptJustNow();

		assertThat(this.tools.getEarningsCalendar(null, null, null).uncovered()).isEmpty();
	}

	@Test
	@DisplayName("an excluded fund is named as excluded, not silently absent")
	void excludedFundIsVisible() {
		// A fund that simply vanished from the sweep would read as covered and quiet. Refused and
		// never-reporting are different answers: one is actionable, the other is nothing to do.
		this.calendar.writeRefresh(new Refresh(NOW, 83, 1, List.of("6088.HK"),
				List.of(), today().plusDays(300), List.of("SCWX.L")));

		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(null, null, null);

		assertThat(report.uncovered())
				.as("refused: a US-listed line usually answers where a home-exchange one does not")
				.containsExactly("6088.HK");
		assertThat(report.neverReport())
				.as("excluded by design: a fund has no earnings, so nothing is missing")
				.containsExactly("SCWX.L");
		assertThat(this.tools.getLastEarningsReport("scwx.l").reason()).contains("does not report earnings");
	}

	@Test
	@DisplayName("a report due today with no result yet is not the last report")
	void dueTodayIsNotTheLastReport() {
		sweptJustNow();
		seed(today().minusDays(90), "1.10", "1.18");
		seed(today(), "1.30", null);
		assertThat(this.tools.getLastEarningsReport(SYMBOL).epsActual()).isEqualTo("1.18");

		seed(today(), "1.30", "1.41");
		assertThat(this.tools.getLastEarningsReport(SYMBOL).epsActual()).isEqualTo("1.41");
	}

	@Test
	@DisplayName("a symbol the last sweep got no answer for says so, and claims nothing about its last report")
	void unreachableSymbolIsNamedAsSuch() {
		this.calendar.writeRefresh(new Refresh(NOW, 83, 0, List.of(), List.of(SYMBOL, "NEWCO"),
				today().plusDays(300), List.of(), List.of(), List.of("NEWCO")));

		assertThat(this.tools.getLastEarningsReport("NEWCO").reason())
				.contains("got no answer").doesNotContain("reaches back");
	}
}
