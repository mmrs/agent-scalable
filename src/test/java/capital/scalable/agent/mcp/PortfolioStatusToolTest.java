package capital.scalable.agent.mcp;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;
import capital.scalable.agent.schedule.entity.CycleStateEntity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The server's primary tool, which had no direct test at all.
 *
 * <p>Written after the same gap was closed on the Python side: the rendered coverage warning was
 * pinned by a golden file and the machine-readable field by nothing, so a consumer could have gone
 * on reporting stale prices with no field to tell it otherwise.
 *
 * <p>Here neither half was pinned — {@code PortfolioTools} was never constructed in a test, only
 * enumerated by the safety and feature-surface scans, which check that it exists rather than what
 * it answers.
 *
 * <p>Guarding the human-readable half and not the machine-readable one is the easy asymmetry. For an
 * MCP server there is no human-readable half: every consumer is a program reading these fields.
 */
class PortfolioStatusToolTest extends BaseIT {

	@Autowired
	private PortfolioTools tools;

	@Autowired
	private MongoTemplate mongo;

	@Autowired
	private InstrumentRepository instruments;

	@Autowired
	private InstrumentTableService table;

	@BeforeEach
	void storePortfolio() {
		ingestFixtures();
	}

	private void storeSymbol(String isin, String symbol) {
		this.instruments.seed(new InstrumentEntity(isin, null, symbol, null, null, null, null, null, null,
				"discovery", "test", null, "discovery", null, null, List.of()));
	}

	@Test
	@DisplayName("the status carries how current the monitoring is, beside the verdicts")
	void statusCarriesMonitoringCoverage() {
		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		// A caller that reads the verdicts is handed their currency in the same document, so
		// there is no way to report the figures without it.
		assertThat(status.monitoringSummary()).isNotBlank();
		assertThat(status.verdicts()).isNotEmpty();
	}

	@Test
	@DisplayName("the watched instruments come back alongside the held ones")
	void statusCarriesTheWatchlist() {
		// Two staged skills take the instrument set to research from here, and one of them is
		// explicitly told to use `watchlist`.
		//
		// Returning the field but never filling it would let them research only holdings and
		// answer as though that were everything — the fixtures carry watched names precisely so
		// this cannot pass on an empty account.
		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		assertThat(status.watchlist()).isNotEmpty();
		assertThat(status.watchlist()).allSatisfy(watched -> {
			assertThat(watched.isin()).isNotBlank();
			assertThat(watched.name()).isNotBlank();
		});
		assertThat(status.watchlist()).extracting(PortfolioTools.WatchedInstrument::isin)
				.as("a watched name is not a holding, and must not be listed as one")
				.doesNotContainAnyElementsOf(
						status.verdicts().stream().map(PortfolioTools.HoldingVerdict::isin).toList());
	}

	@Test
	@DisplayName("a name the broker gives no ticker for still carries a symbol to research it by")
	void everyInstrumentCarriesAResearchSymbol() {
		// The broker returns no ticker for most names; the instrument table carries the symbol
		// discovery found, precisely so lookups work.
		//
		// Without surfacing it, a skill told to "use the ticker" searches on a company name
		// instead — "Palantir Technologies" rather than PLTR — which is a worse answer that looks
		// like a normal one.
		PortfolioTools.PortfolioStatus before = this.tools.getPortfolioStatus();
		storeSymbol(before.verdicts().stream().filter(held -> held.ticker() == null)
				.findFirst().orElseThrow().isin(), "HELD");
		storeSymbol(before.watchlist().getFirst().isin(), "WATCHED");
		this.table.refresh();

		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		assertThat(status.verdicts())
				.as("a held row with no ticker and no configured symbol has nothing to research by")
				.anySatisfy(held -> {
					assertThat(held.ticker()).isNull();
					assertThat(held.researchSymbol()).isNotBlank();
				});
		assertThat(status.watchlist())
				.anySatisfy(watched -> assertThat(watched.researchSymbol()).isNotBlank());
	}

	@Test
	@DisplayName("a run with no completed cycle is not reported as current")
	void neverRanIsNotCurrent() {
		// The premise is established rather than assumed: the cycle store is a real collection
		// now, shared by every test in this context, so "nothing has completed" has to be made
		// true here. Reporting no evidence as a clean bill of health is the failure this prevents.
		this.mongo.getCollection(CycleStateEntity.COLLECTION).drop();

		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		assertThat(status.monitoringCurrent()).isFalse();
		assertThat(status.monitoringSummary()).contains("has ever completed");
	}

	@Test
	@DisplayName("the session mode is stated, never omitted")
	void sessionModeIsAlwaysStated() {
		// Required of every brief and alert, and the tool is where a host reads it from.
		assertThat(this.tools.getPortfolioStatus().sessionMode()).isNotBlank();
	}

	@Test
	@DisplayName("a suppressed verdict is distinguishable from one that did not fire")
	void suppressionIsVisible() {
		PortfolioTools.PortfolioStatus status = this.tools.getPortfolioStatus();

		// Both fields present on every verdict: muted says why it is silent, actionable says
		// whether it would have spoken.
		assertThat(status.verdicts()).allSatisfy(verdict -> {
			assertThat(verdict.action()).isNotBlank();
			assertThat(verdict.muted()).isNotNull();
		});
	}
}
