package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * With no API key configured — which is the state this machine is actually in.
 */
class EarningsToolsTest extends BaseIT {

	@Autowired
	private EarningsTools tools;

	@Test
	@DisplayName("no API key reports unavailable rather than failing")
	void unavailableIsStated() {
		// Absence of market data must not read as the agent being broken.
		EarningsTools.EarningsReport report = this.tools.getEarningsCalendar(false);

		assertThat(report.available()).isFalse();
		assertThat(report.reason()).contains("API key");
		assertThat(report.hits()).isEmpty();
	}

	@Test
	@DisplayName("an unavailable calendar never invents a hit")
	void neverInventsHits() {
		assertThat(this.tools.getEarningsCalendar(true).hits()).isEmpty();
	}
}
