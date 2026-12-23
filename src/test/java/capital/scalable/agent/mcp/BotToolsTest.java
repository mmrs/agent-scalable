package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "Is the bot running" is now "is the server running". This reports the parts honestly rather than
 * pretending there are still processes to start and stop.
 */
class BotToolsTest extends BaseIT {

	@Autowired
	private BotTools tools;

	@Test
	@DisplayName("every background component is reported")
	void reportsEveryComponent() {
		assertThat(this.tools.getBackgroundStatus()).extracting(Component::name)
				// earnings-coverage is separate from earnings on purpose: the schedule can be
				// running perfectly while the provider refuses some of the instruments it sweeps.
				//
				// Exact rather than "contains": a ticker that ships without appearing here is
				// invisible, and the reminder one did exactly that until someone read the status.
				.containsExactlyInAnyOrder("monitor", "earnings", "earnings-coverage",
						"reports", "chat", "market-data",
						"trade-history", "reminders", "power", "settings");
	}

	@Test
	@DisplayName("a disabled monitor says so, and that the scheduled portfolio read stops with it")
	void disabledMonitorIsExplained() {
		// "off" must never be ambiguous between "switched off" and "broken".
		assertThat(this.tools.getBackgroundStatus())
				.filteredOn(component -> component.name().equals("monitor"))
				.singleElement()
				.satisfies(component -> {
					assertThat(component.enabled()).isFalse();
					assertThat(component.detail()).contains("disabled by configuration").contains("ingest_refresh");
				});
	}

	@Test
	@DisplayName("an unconfigured component explains what it is missing")
	void unconfiguredIsExplained() {
		assertThat(this.tools.getBackgroundStatus())
				.filteredOn(component -> !component.configured())
				.allSatisfy(component -> assertThat(component.detail()).isNotBlank());
	}

	@Test
	@DisplayName("market data without a key is reported unavailable, not broken")
	void marketDataWithoutKey() {
		assertThat(this.tools.getBackgroundStatus())
				.filteredOn(component -> component.name().equals("market-data"))
				.singleElement()
				.satisfies(component -> assertThat(component.detail()).contains("no API key"));
	}

	@Test
	@DisplayName("nothing here starts or stops anything")
	void readOnly() {
		// Offering start/stop would recreate the lifecycle consolidation removed, and would let a
		// model silence monitoring.
		assertThat(BotTools.class.getMethods())
				.filteredOn(method -> method.isAnnotationPresent(
						org.springframework.ai.mcp.annotation.McpTool.class))
				.allSatisfy(method -> assertThat(method.getName()).startsWith("get"));
	}
}
