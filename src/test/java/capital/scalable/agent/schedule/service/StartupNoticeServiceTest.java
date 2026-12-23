package capital.scalable.agent.schedule.service;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.health.service.StoredSessionModeService;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import java.util.Optional;
import java.time.ZoneOffset;
import java.time.Instant;
import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The message a deployment sends about itself.
 *
 * <p>Composition is tested apart from delivery on purpose: what the text says is the part a person
 * reads on a phone, and it must be legible without the server running.
 */
@DisplayName("the start-up notice")
class StartupNoticeServiceTest {

	private static Component up(String name) {
		return new Component(name, true, true, "fine");
	}

	private static Component down(String name, String why) {
		return new Component(name, false, true, why);
	}

	@Test
	@DisplayName("says everything is operational only when everything is")
	void allOperational() {
		String text = StartupNoticeService.compose(
				List.of(up("monitor"), up("earnings"), up("reports")), SessionMode.READ_ONLY);

		assertThat(text).startsWith("🚀 Agent deployed\nall services operational");
		assertThat(text).contains("✅ monitor").contains("✅ earnings").contains("✅ reports");
		assertThat(text).doesNotContain("⚠️");
	}

	@Test
	@DisplayName("counts what needs attention rather than claiming all is well")
	void degradedIsCounted() {
		// The failure mode this guards: a header that always reads "all operational" while a line
		// below it quietly says the digest is off. The header is what a notification preview shows.
		String text = StartupNoticeService.compose(
				List.of(up("monitor"), down("earnings", "disabled by configuration"), up("reports")),
				SessionMode.UNKNOWN);

		assertThat(text).startsWith("🚀 Agent deployed\n1 of 3 services need attention");
		assertThat(text).contains("⚠️ earnings — disabled by configuration");
		assertThat(text).contains("✅ monitor");
	}

	@Test
	@DisplayName("stamps the session and agent mode, and never softens UNKNOWN")
	void stampsMode() {
		assertThat(StartupNoticeService.compose(List.of(up("monitor")), SessionMode.UNKNOWN))
				.contains("🔐 <b>UNKNOWN</b> ⚠️ · 🤖 MONITOR")
				.doesNotContain("READ-ONLY");
		assertThat(StartupNoticeService.compose(List.of(up("monitor")), SessionMode.READ_ONLY))
				.contains("🔐 <b>READ-ONLY</b> ✅ · 🤖 MONITOR");
	}

	@Test
	@DisplayName("every component reaches the text, so none is silently dropped")
	void everyComponentIsListed() {
		List<Component> components = List.of(up("monitor"), up("earnings"), up("reports"),
				up("chat"), up("market-data"));

		String text = StartupNoticeService.compose(components, SessionMode.UNKNOWN);

		// One table row each; the table shortens some names to fit a phone, so rows are counted.
		assertThat(text.split("✅ ", -1).length - 1).isEqualTo(components.size());
		assertThat(text).contains("✅ prices");
	}

	@Test
	@DisplayName("a working component says what you can do, not how it is configured")
	void operationalLinesReadAsCapabilities() {
		// The reading is written for a model diagnosing a fault; this message is read by a person.
		// "writing to output" and "a key is set" answer a question nobody on a phone asked.
		String text = StartupNoticeService.compose(List.of(
				new Component("reports", true, true, "writing to output"),
				new Component("market-data", true, true, "a key is set; whether it is accepted...")),
				SessionMode.UNKNOWN);

		assertThat(text).containsPattern("✅ reports +ask me for any report");
		assertThat(text).containsPattern("✅ prices +prices, earnings dates");
		assertThat(text).doesNotContain("writing to output").doesNotContain("a key is set");
	}

	@Test
	@DisplayName("a broken component keeps its diagnostic, which is what you want then")
	void brokenLinesKeepTheDetail() {
		String text = StartupNoticeService.compose(List.of(
				new Component("reports", true, false, "output is not writable, so a report has "
						+ "nowhere to land"),
				new Component("chat", false, true, "agent.chat.enabled is false")),
				SessionMode.UNKNOWN);

		assertThat(text).contains("⚠️ reports — output is not writable");
		assertThat(text).contains("⚠️ chat — agent.chat.enabled is false");
		assertThat(text).doesNotContain("ask me for the portfolio");
	}

	@Test
	@DisplayName("a component nobody has written a sentence for still appears")
	void unknownComponentFallsBackToItsDetail() {
		// Falling back rather than dropping: a component added later must be visible in the notice
		// before someone remembers to give it a phrase.
		assertThat(StartupNoticeService.compose(
				List.of(new Component("something-new", true, true, "wired and idle")),
				SessionMode.UNKNOWN))
				.containsPattern("✅ something-new +wired and idle");
	}

	@Test
	@DisplayName("carries no amount or share count, as no pushed message may")
	void carriesNoPositionSize() {
		// The property PushedMessageSurfaceTest holds across the whole pushed inventory. Asserted
		// here too because this message is composed from configuration rather than from a verdict,
		// and so would not fail that test's fixtures if it ever started quoting a figure.
		String text = StartupNoticeService.compose(
				List.of(up("monitor"), up("earnings")), SessionMode.UNKNOWN);

		assertThat(text).doesNotContain("€").doesNotContain(" shares").doesNotContain("EUR");
	}

	@Test
	@DisplayName("working services are a monospace table, with report times as a column")
	void workingServicesAreATable() {
		String text = StartupNoticeService.compose(
				List.of(up("monitor"), up("reports"), down("chat", "agent.chat.enabled is false")),
				SessionMode.READ_ONLY,
				List.of(new BackgroundStatusService.ReportTime("brief", "08:00"),
						new BackgroundStatusService.ReportTime("P&L", "23:15"),
						new BackgroundStatusService.ReportTime("market", "off")));

		assertThat(text).contains("<pre>✅ monitor  watching your holdings\n"
				+ "✅ reports  brief  08:00\n            P&amp;L    23:15\n"
				+ "            market off\n            or ask me any time</pre>");
		// A broken service is not squeezed into a column; its whole reason follows the table.
		assertThat(text).endsWith("</pre>\n⚠️ chat — agent.chat.enabled is false");
		assertThat(text).doesNotContainPattern("\\d{2}\\.\\d{2}\\.\\d{4}");
	}

	@Test
	@DisplayName("no table line is wider than a phone, whatever a component has to say")
	void linesFitAPhone() {
		String text = StartupNoticeService.compose(List.of(up("monitor"), up("reminders"),
				new Component("settings", true, true, "in step with the database; applies at the next start: "
						+ "agent.watch.cron, agent.market-hours.zone"),
				new Component("later", true, true, "a sentence nobody has shortened for the table yet")),
				SessionMode.READ_ONLY);

		String table = text.substring(text.indexOf("<pre>") + 5, text.indexOf("</pre>"));
		assertThat(table.lines()).allSatisfy(line -> assertThat(line).hasSizeLessThanOrEqualTo(37));
		assertThat(table).contains("✅ settings   saved; some apply at\n              the next start");
	}

	@Test
	@DisplayName("a label longer than the column still keeps a space, and the column widens for all")
	void longLabelKeepsItsSpace() {
		String text = StartupNoticeService.compose(List.of(up("reports")), SessionMode.READ_ONLY,
				List.of(new BackgroundStatusService.ReportTime("brief", "08:00"),
						new BackgroundStatusService.ReportTime("projection", "23:15")));

		assertThat(text).contains("✅ reports  brief      08:00\n"
				+ "            projection 23:15\n");
	}

	@Test
	@DisplayName("no report label is wider than projection's, so the notice fits a phone")
	void reportLabelsFitAPhone() {
		// "earnings reaction" shipped once and wrapped every "next 06:00" onto its own line.
		for (ResearchKind kind : ResearchKind.values()) {
			assertThat(BackgroundStatusService.reportLabel(ResearchScheduleService.label(kind)))
					.as(kind.name()).hasSizeLessThanOrEqualTo("projection".length());
		}
	}

	@Test
	@DisplayName("a check older than this start is not the session's mode now")
	void anOldCheckIsUnknown() {
		Instant start = Instant.parse("2026-12-23T06:25:00Z");
		StoredSessionModeService modes = mock(StoredSessionModeService.class);
		AlertDeliveryService delivery = mock(AlertDeliveryService.class);
		when(delivery.notifyOperationalHtml(any())).thenReturn(new AlertDeliveryService.Result(1, 0));
		StartupNoticeService notice = new StartupNoticeService(mock(BackgroundStatusService.class), delivery, modes,
				Clock.fixed(start, ZoneOffset.UTC));

		when(modes.current()).thenReturn(Optional.of(
				new StoredSessionModeService.Checked(SessionMode.READ_ONLY, null, null, start.minusSeconds(60))));
		assertThat(notice.announce()).contains("UNKNOWN").doesNotContain("READ-ONLY");

		when(modes.current()).thenReturn(Optional.of(
				new StoredSessionModeService.Checked(SessionMode.READ_ONLY, null, null, start.plusSeconds(5))));
		assertThat(notice.announce()).contains("READ-ONLY");
	}
}
