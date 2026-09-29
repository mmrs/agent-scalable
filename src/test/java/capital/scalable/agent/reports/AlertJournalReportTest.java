package capital.scalable.agent.reports;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The journal as a report of its own, which is what lets it be rewritten through the day.
 *
 * <p>Nothing here is computed: every figure was written by the monitor at the time it spoke.
 */
class AlertJournalReportTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

	private static AlertJournalEntity section(String at, String kind, String name) {
		return new AlertJournalEntity(null, at.substring(0, 10), LocalDateTime.parse(at),
				"READ-ONLY", "EUR", null,
				List.of(new AlertJournalEntity.Entry(kind, name, "up 13.77%")));
	}

	private static AlertJournalReport report(List<AlertJournalEntity> sections) {
		return AlertJournalReport.from(LocalDate.of(2026, 8, 9),
				LocalDateTime.parse("2026-08-09T15:30:00"), SessionMode.READ_ONLY, sections);
	}

	@Test
	@DisplayName("a cycle's readings render with the time, the name and the headline")
	void rendersTheReadings() {
		String html = this.renderer.render(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow"))));

		assertThat(html).contains("09:57").contains("ServiceNow").contains("up 13.77%")
				.contains("READ-ONLY").contains("Alert Journal");
	}

	@Test
	@DisplayName("the hour it was written is on the page, because it is rewritten through the day")
	void carriesItsOwnGeneratedTime() {
		// A reader opening it at noon has to know how much of the day it covers.
		assertThat(this.renderer.render(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow")))))
				.contains("generated 15:30");
	}

	@Test
	@DisplayName("the mode badges are on the page, a quiet day included")
	void carriesTheModeBadges() {
		// The reporting rule asks it of every report, and on a quiet day this is the only line
		// that says the session was checked at all.
		assertThat(this.renderer.render(report(List.of())))
				.contains("SC SESSION READ-ONLY").contains("AGENT MONITOR");
	}

	@Test
	@DisplayName("a session that is not read-only is flagged rather than stated flatly")
	void anUnsafeSessionIsFlagged() {
		String html = this.renderer.render(AlertJournalReport.from(LocalDate.of(2026, 8, 9),
				LocalDateTime.parse("2026-08-09T15:30:00"), SessionMode.UNKNOWN, List.of()));

		assertThat(html).contains("badge warn").contains("SC SESSION");
	}

	@Test
	@DisplayName("a quiet day says so rather than reading as a monitor that was down")
	void quietDayIsHonest() {
		// Those are different claims, and a silent cycle writes nothing at all.
		String html = this.renderer.render(report(List.of()));

		assertThat(html).contains("Nothing fired today").contains("not that the monitor was down");
	}

	@Test
	@DisplayName("a page written on a later day names the date it was written, not just the hour")
	void aLaterRenderNamesItsDate() {
		// The stamp says how much of the day the page holds. Rendered the next morning it would
		// otherwise read as that morning's, under a heading dated the day before.
		String html = this.renderer.render(AlertJournalReport.from(LocalDate.of(2026, 8, 9),
				LocalDateTime.parse("2026-08-10T09:15:00"), SessionMode.READ_ONLY, List.of()));

		assertThat(html).contains("generated 10.08.2026 09:15");
	}

	@Test
	@DisplayName("SELL and BUY are coloured as the opposite directions they are")
	void directionsAreOpposite() {
		String html = this.renderer.render(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow"),
				section("2026-08-09T11:30:00", "BUY", "Nvidia"),
				section("2026-08-09T15:30:00", "WATCH", "Shopify"))));

		assertThat(html).contains("tag-sell").contains("tag-buy").contains("tag-flat");
	}

	@Test
	@DisplayName("the header counts every reading, not every cycle")
	void countsReadings() {
		AlertJournalReport report = report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow"),
				section("2026-08-09T15:30:00", "BUY", "Nvidia")));

		assertThat(report.fired()).isEqualTo(2);
		assertThat(report.sections()).hasSize(2);
	}
}
