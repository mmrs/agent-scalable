package capital.scalable.agent.console.controller;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.PnlNoticeProperties;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a setting's control offers only the values its binding accepts")
class SettingsWidgetTest {

	private static Optional<Type> typeOf(String component) {
		return Arrays.stream(PnlNoticeProperties.class.getRecordComponents())
				.filter(each -> each.getName().equals(component))
				.map(each -> each.getGenericType()).findFirst();
	}

	@Test
	@DisplayName("the P/L notice's closes and running total offer no DAY, which the binding refuses")
	void dayIsNotOffered() {
		assertThat(SettingsController.widget("agent.pnl-notice.closes", typeOf("closes"), List.of())
				.options()).containsExactly("WEEK", "MONTH", "YEAR");
		assertThat(SettingsController.widget("agent.pnl-notice.running", typeOf("running"), "MONTH")
				.options()).containsExactly("WEEK", "MONTH", "YEAR");
	}

	@Test
	@DisplayName("a key with nothing refused keeps every value of its type")
	void othersKeepEveryValue() {
		assertThat(SettingsController.widget("agent.other", typeOf("closes"), List.of()).options())
				.contains("DAY");
	}

	@Test
	@DisplayName("the reports' provider is picked from the configured providers")
	void reportProviderIsAChoice() {
		SettingsController.Widget widget =
				SettingsController.providerChoice(List.of("antigravity", "claude"), "antigravity");
		assertThat(widget.kind()).isEqualTo("choice");
		assertThat(widget.options()).containsExactly("antigravity", "claude");
		assertThat(widget.selected()).containsExactly("antigravity");
	}

	@Test
	@DisplayName("a provider value naming none configured stays shown, never the first option")
	void unknownProviderStaysShown() {
		assertThat(SettingsController.providerChoice(List.of("antigravity", "claude"), "")
				.options()).containsExactly("", "antigravity", "claude");
		assertThat(SettingsController.providerChoice(List.of("antigravity", "claude"), "gemini")
				.selected()).containsExactly("gemini");
	}

	@Test
	@DisplayName("choices saved over an empty list, stored as text, stay picked")
	void choicesStoredAsTextStayPicked() {
		assertThat(SettingsController.widget("agent.other", typeOf("closes"), "WEEK, MONTH").selected())
				.containsExactlyInAnyOrder("WEEK", "MONTH");
	}
}
