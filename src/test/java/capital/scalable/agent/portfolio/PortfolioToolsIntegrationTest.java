package capital.scalable.agent.portfolio;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.mcp.PortfolioTools;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The tools against the shipped fixtures, through the real application context — broker read,
 * normalisation, engine and mode detection in one path, exactly as a host would reach them.
 */
class PortfolioToolsIntegrationTest extends BaseIT {

	@Autowired
	private PortfolioTools tools;

	@Test
	@DisplayName("status returns a verdict for every priced holding")
	void statusReturnsVerdicts() {
		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		assertThat(status.verdicts()).isNotEmpty();
		assertThat(status.verdicts()).allSatisfy(verdict -> {
			assertThat(verdict.isin()).isNotBlank();
			assertThat(verdict.action()).isIn("SELL", "BUY", "HOLD");
			assertThat(verdict.price()).isNotNull();
		});
	}

	@Test
	@DisplayName("the session mode is reported, and is not silently READ-ONLY")
	void reportsSessionMode() {
		// The fixtures do not report scope, so the honest answer is UNKNOWN.
		assertThat(this.tools.getPortfolioStatus().sessionMode()).isEqualTo("UNKNOWN");
	}

	@Test
	@DisplayName("the agent mode is MONITOR")
	void reportsAgentMode() {
		assertThat(this.tools.getPortfolioStatus().agentMode()).isEqualTo("MONITOR");
	}

	@Test
	@DisplayName("actionable is a subset of verdicts, and excludes muted ones")
	void actionableIsConsistent() {
		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		assertThat(status.actionable()).allSatisfy(verdict -> {
			assertThat(verdict.actionable()).isTrue();
			assertThat(verdict.muted()).isFalse();
			assertThat(verdict.action()).isIn("SELL", "BUY");
		});
		assertThat(status.actionable().size()).isLessThanOrEqualTo(status.verdicts().size());
	}

	@Test
	@DisplayName("figures are typed values, not rendered text")
	void figuresAreTyped() {
		// This is what makes "never invent a number" structural: a caller receives fields, so
		// there is no table to paraphrase incorrectly.
		PortfolioTools.HoldingVerdict verdict = this.tools.getPortfolioStatus().verdicts().get(0);

		assertThat(verdict.price()).isInstanceOf(BigDecimal.class);
		assertThat(verdict.profitLossPercent()).isNotNull();
	}

	@Test
	@DisplayName("a holding can be explained by name")
	void explainByName() {
		assertThat(this.tools.explainVerdict("NVIDIA").name()).contains("NVIDIA");
	}

	@Test
	@DisplayName("a holding can be explained by ISIN")
	void explainByIsin() {
		assertThat(this.tools.explainVerdict("US67066G1040").isin()).isEqualTo("US67066G1040");
	}

	@Test
	@DisplayName("an explanation carries the evidence, not just the verdict")
	void explanationCarriesEvidence() {
		// A suggestion without its arithmetic is not reviewable.
		PortfolioTools.HoldingVerdict verdict = this.tools.explainVerdict("NVIDIA");

		assertThat(verdict.averageCost()).isNotNull();
		assertThat(verdict.price()).isNotNull();
		assertThat(verdict.sellAt()).isNotNull();
		assertThat(verdict.buyAt()).isNotNull();
		assertThat(verdict.toward()).isNotBlank();
	}

	@Test
	@DisplayName("an unknown instrument is refused, never answered with a different holding")
	void unknownIsRefused() {
		assertThatExceptionOfType(IllegalArgumentException.class)
				.isThrownBy(() -> this.tools.explainVerdict("NOSUCHTHING"))
				.satisfies(ex -> assertThat(ex.getMessage()).contains("NOSUCHTHING"));
	}
}
