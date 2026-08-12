package capital.scalable.agent.schedule.service;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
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

		assertThat(text).startsWith("🚀 Agent deployed — all services operational");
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

		assertThat(text).startsWith("🚀 Agent deployed — 1 of 3 services need attention");
		assertThat(text).contains("⚠️ earnings — disabled by configuration");
		assertThat(text).contains("✅ monitor");
	}

	@Test
	@DisplayName("stamps the session and agent mode, and never softens UNKNOWN")
	void stampsMode() {
		assertThat(StartupNoticeService.compose(List.of(up("monitor")), SessionMode.UNKNOWN))
				.contains("SC SESSION UNKNOWN · AGENT MONITOR")
				.doesNotContain("READ-ONLY");
		assertThat(StartupNoticeService.compose(List.of(up("monitor")), SessionMode.READ_ONLY))
				.contains("SC SESSION READ-ONLY · AGENT MONITOR");
	}

	@Test
	@DisplayName("every component reaches the text, so none is silently dropped")
	void everyComponentIsListed() {
		List<Component> components = List.of(up("monitor"), up("earnings"), up("reports"),
				up("chat"), up("market-data"));

		String text = StartupNoticeService.compose(components, SessionMode.UNKNOWN);

		assertThat(components).allSatisfy(component ->
				assertThat(text).contains(component.name()));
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

		assertThat(text).contains("✅ reports — ask me for the portfolio, P&L or market brief");
		assertThat(text).contains("✅ market-data — prices and earnings dates are available");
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
				.contains("✅ something-new — wired and idle");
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
}
