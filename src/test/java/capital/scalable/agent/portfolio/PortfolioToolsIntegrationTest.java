package capital.scalable.agent.portfolio;

import java.util.List;
import capital.scalable.agent.portfolio.service.PortfolioService;
import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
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
	private PortfolioService portfolio;

	@Autowired
	private PortfolioTools tools;

	@BeforeEach
	void storePortfolio() {
		ingestFixtures();
	}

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
		assertThat(this.tools.explainVerdict("NVIDIA").verdict().name()).contains("NVIDIA");
	}

	@Test
	@DisplayName("a holding can be explained by ISIN")
	void explainByIsin() {
		assertThat(this.tools.explainVerdict("US67066G1040").verdict().isin()).isEqualTo("US67066G1040");
	}

	@Test
	@DisplayName("an explanation carries the evidence, not just the verdict")
	void explanationCarriesEvidence() {
		// A suggestion without its arithmetic is not reviewable.
		PortfolioTools.HoldingVerdict verdict = this.tools.explainVerdict("NVIDIA").verdict();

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

	@Test
	@DisplayName("a market-data symbol names its holding, and text naming nothing exactly falls back to names")
	void explainBySymbol() {
		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();
		String last = snapshot.verdicts().getLast().isin();

		assertThat(snapshot.find("arm", verdict -> last.equals(verdict.isin()) ? "ARM" : "X", isin -> null).orElseThrow().isin())
				.isEqualTo(last);
		assertThat(snapshot.find("vidia", verdict -> null, isin -> null)).as("part of a word names nothing").isEmpty();
		assertThat(this.tools.explainVerdict("NVIDIA").dataAsOf()).isNotBlank();
		assertThat(this.tools.getPortfolioStatus().dataAsOf()).isNotBlank();
	}

	@Test
	@DisplayName("an unpriced holding is named only for its own name, symbol or ISIN")
	void whyThereIsNoVerdict() {
		PortfolioService.Snapshot read = this.portfolio.snapshot();
		PortfolioService.Snapshot unpriced = new PortfolioService.Snapshot(read.sessionMode(), "MONITOR", "EUR", List.of(),
				List.of(), List.of(), List.of("Bavarian Pharma (DE1): 3 units held but no price"), null, null, 0, List.of("DE1"));

		for (String asked : List.of("de1", "BPH", "pharma")) {
			assertThat(unpriced.whyNoVerdict(asked, isin -> "BPH")).as(asked).isPresent();
		}
		assertThat(unpriced.whyNoVerdict("ARM", isin -> "BPH")).isEmpty();
		assertThat(unpriced.whyNoVerdict("units", isin -> "BPH")).isEmpty();
	}

	@Test
	@DisplayName("an unpriced holding is never answered with a priced one that shares its name")
	void anUnpricedHoldingIsNotMistaken() {
		PortfolioService.Snapshot read = this.portfolio.snapshot();
		String word = "NVIDIA";
		assertThat(read.find(word, verdict -> null, isin -> null)).isPresent();

		assertThat(withIssue(read, "NVIDIA (DE1): 3 units held").find(word, verdict -> null, isin -> null)).isEmpty();
		assertThat(withIssue(read, "Acme (DE1): 3 units held").find(word, verdict -> null, isin -> word))
				.as("its symbol is a word of another's name").isEmpty();
		assertThat(withIssue(read, "Acme Fund (Acc) (?): 3 units held").whyNoVerdict("acme fund", isin -> null)).isPresent();
		assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(() ->
				withIssue(read, "Vanguard Energy (DE1): 3 units held").find("vanguard", verdict -> null, isin -> null))
				.withMessageContaining("DE1");
	}

	private static PortfolioService.Snapshot withIssue(PortfolioService.Snapshot read, String issue) {
		return new PortfolioService.Snapshot(read.sessionMode(), "MONITOR", "EUR", read.verdicts(), read.holdings(),
				List.of(), List.of(issue), null, null, 0, List.of());
	}

	@Test
	@DisplayName("an unrealized result nobody can know is absent, not zero")
	void anUnknownResultIsAbsent() {
		PortfolioService.Snapshot read = this.portfolio.snapshot();

		assertThat(read.unrealisedAbsolute()).isNotNull();
		assertThat(new PortfolioService.Snapshot(read.sessionMode(), "MONITOR", "EUR", List.of(), List.of(), List.of(),
				List.of(PortfolioService.NOTHING_STORED), null, null, 0).unrealisedAbsolute()).isNull();
	}
}
