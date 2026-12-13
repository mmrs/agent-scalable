package capital.scalable.agent.console.controller;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the settings page names each part of a section, so no setting reads as another's")
class SettingsLayoutTest {

	private static SettingsController.Row row(String key) {
		String name = key.substring("agent.".length());
		return new SettingsController.Row(key, name, name, null, "", "", false, true, false, null,
				null, SettingsController.Widget.of("text"));
	}

	private static SettingsController.Section section(String id, String... keys) {
		return new SettingsController.Section(id, id, "", null, SettingsController.switchFirst(
				Stream.of(keys).map(SettingsLayoutTest::row).toList()));
	}

	@Test
	@DisplayName("the reports' own settings head the section; each report follows under its name, switch first")
	void scheduledReportsInParts() {
		var section = section("scheduled-reports", "agent.scheduled-reports.market.cron",
				"agent.scheduled-reports.market.enabled", "agent.scheduled-reports.model-effort",
				"agent.scheduled-reports.model-provider", "agent.scheduled-reports.pnl.cron",
				"agent.scheduled-reports.tick");

		assertThat(section.parts()).extracting(SettingsController.Part::title)
				.containsExactly("All reports", "Market brief", "Realized P/L");
		assertThat(section.parts().getFirst().rows()).extracting(SettingsController.Row::key)
				.containsExactly("agent.scheduled-reports.model-effort",
						"agent.scheduled-reports.model-provider", "agent.scheduled-reports.tick");
		assertThat(section.parts().get(1).rows()).extracting(SettingsController.Row::key)
				.containsExactly("agent.scheduled-reports.market.enabled",
						"agent.scheduled-reports.market.cron");
	}

	@Test
	@DisplayName("a report's file name and measuring settings show beside its switch; the keys stay")
	void reportSettingsShownTogether() {
		assertThat(SettingsController.shownAs("reports.market-filename"))
				.isEqualTo("scheduled-reports.market.filename");
		assertThat(SettingsController.shownAs("reports.earnings-reaction-filename"))
				.isEqualTo("scheduled-reports.earnings-reaction.filename");
		assertThat(SettingsController.shownAs("reports.max-news-per-instrument"))
				.isEqualTo("scheduled-reports.portfolio.max-news-per-instrument");
		assertThat(SettingsController.shownAs("reports.logos-enabled"))
				.isEqualTo("scheduled-reports.logos-enabled");
		assertThat(SettingsController.shownAs("earnings.reaction.windows"))
				.isEqualTo("scheduled-reports.earnings-reaction.windows");
		assertThat(SettingsController.shownAs("earnings.reaction.digest-windows"))
				.isEqualTo("earnings.reaction.digest-windows");
		assertThat(SettingsController.shownAs("prices.change-windows"))
				.isEqualTo("scheduled-reports.change-windows");
		assertThat(SettingsController.shownAs("earnings.calendar.horizon"))
				.isEqualTo("earnings.calendar.horizon");
	}

	@Test
	@DisplayName("a section with no nested keys is one part with no heading")
	void flatSectionHasNoHeading() {
		var section = section("watch", "agent.watch.down", "agent.watch.enabled", "agent.watch.up");

		assertThat(section.parts()).hasSize(1);
		assertThat(section.parts().getFirst().title()).isNull();
		assertThat(section.parts().getFirst().rows()).extracting(SettingsController.Row::key)
				.first().isEqualTo("agent.watch.enabled");
	}

	@Test
	@DisplayName("a nested key is labelled below its part, not with the part repeated")
	void labelDropsThePart() {
		assertThat(SettingsController.title(SettingsController.withinPart("calendar.sweep")))
				.isEqualTo("Sweep");
		assertThat(SettingsController.title(SettingsController.withinPart("realert.buy.up")))
				.isEqualTo("Buy › up");
		assertThat(SettingsController.partTitle("earnings", "", true)).isEqualTo("Digest");
		assertThat(SettingsController.partTitle("reminders", "before-close", true))
				.isEqualTo("Before close");
	}

	@Test
	@DisplayName("sections land under the headings that say what they are for; the rest under System")
	void sectionsUnderTheirHeadings() {
		List<SettingsController.Group> groups = SettingsController.groups(Stream.of("alerts",
				"verdict", "monitor", "projection", "broker")
				.map(id -> new SettingsController.Section(id, id, "", null, List.of())).toList());

		assertThat(groups).extracting(SettingsController.Group::title)
				.containsExactly("Alerts", "Where alerts go", "Market data", "Account", "System");
	}
}
