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
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The journal as a report of its own, which is what lets it be rewritten through the day.
 *
 * <p>Nothing here is computed: every figure was written by the monitor at the time it spoke.
 */
class AlertJournalReportTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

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
		String text = ReportText.of(this.documents.of(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow")))));

		assertThat(text).contains("09:57").contains("ServiceNow").contains("up 13.77%")
				.contains("READ-ONLY").contains("Alert journal");
	}

	@Test
	@DisplayName("the page says which day it covers and no time of its own, as it is read from the store on opening")
	void carriesItsOwnGeneratedTime() {
		assertThat(ReportText.of(this.documents.of(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow"))))))
				.contains("Sun 09 Aug 2026").doesNotContain("generated").doesNotContain("15:30");
	}

	@Test
	@DisplayName("the page carries no mode badges: it is a console page, and the console shows the session")
	void carriesTheModeBadges() {
		// The reporting rule asks it of every report, and on a quiet day this is the only line
		// that says the session was checked at all.
		assertThat(ReportText.of(this.documents.of(report(List.of()))))
				.doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("an unsafe session adds no badge to the page either")
	void anUnsafeSessionIsFlagged() {
		String text = ReportText.of(this.documents.of(AlertJournalReport.from(LocalDate.of(2026, 8, 9),
				LocalDateTime.parse("2026-08-09T15:30:00"), SessionMode.UNKNOWN, List.of())));

		assertThat(text).doesNotContain("SC SESSION");
	}

	@Test
	@DisplayName("a quiet day says so rather than reading as a monitor that was down")
	void quietDayIsHonest() {
		// Those are different claims, and a silent cycle writes nothing at all.
		String text = ReportText.of(this.documents.of(report(List.of())));

		assertThat(text).contains("No alert is stored for this day").contains("or no cycle ran");
	}

	@Test
	@DisplayName("SELL and BUY are coloured as the opposite directions they are")
	void directionsAreOpposite() {
		String text = ReportText.of(this.documents.of(report(List.of(
				section("2026-08-09T09:57:00", "SELL", "ServiceNow"),
				section("2026-08-09T11:30:00", "BUY", "Nvidia"),
				section("2026-08-09T15:30:00", "WATCH", "Shopify")))));

		assertThat(text).contains("SELL\ndown\nServiceNow").contains("BUY\nup\nNvidia").contains("WATCH\nmuted\nShopify");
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
