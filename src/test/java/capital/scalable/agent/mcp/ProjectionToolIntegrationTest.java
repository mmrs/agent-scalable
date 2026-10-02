package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;
import capital.scalable.agent.cash.repository.CashFlowHistoryRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The projection tool against the shipped fixtures, writing to a temporary directory. */
class ProjectionToolIntegrationTest extends BaseIT {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	@Autowired
	private ReportTools tools;

	@Autowired
	private ScClient client;

	@Autowired
	private CashFlowHistoryRepository cash;

	@Autowired
	private MongoTemplate mongo;

	@Test
	@DisplayName("without a contribution the report is written, carrying the broker's own total")
	void writesTheReport() {
		ReportTools.BuiltProjection built = this.tools.buildProjectionReport(null);

		assertThat(Path.of(built.path())).exists();
		assertThat(built.path()).endsWith("Projection.html");
		assertThat(built.total()).isEqualTo("48269.82");
		assertThat(built.cash()).isEqualTo("3180.22");
		assertThat(built.monthlyContribution()).isEqualTo("0.00");
		assertThat(built.scenarios()).extracting(ReportTools.ProjectionScenario::basis)
				.contains("zero");
		assertThat(built.notices()).contains("Assumes no future contribution.");
	}

	@Test
	@DisplayName("with a contribution the figures come back and the archive is left alone")
	void whatIfWritesNothing() throws Exception {
		Path written = Path.of(this.tools.buildProjectionReport(null).path());
		Files.delete(written);

		ReportTools.BuiltProjection built = this.tools.buildProjectionReport("500");

		assertThat(built.path()).isNull();
		assertThat(built.monthlyContribution()).isEqualTo("500.00");
		assertThat(written).doesNotExist();
	}

	@Test
	@DisplayName("a contribution that is not a number is refused, not read as zero")
	void refusesNonNumbers() {
		assertThatThrownBy(() -> this.tools.buildProjectionReport("five hundred"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("not a number");
	}

	@Test
	@DisplayName("the breakdown's realized part is the P&L report's own total, and the parts sum")
	void realizedMatchesThePnlReport() {
		// A deposit before every fixture trade, so the history counts as complete and lifetime
		// P/L, and with it the breakdown, is stated. Removed afterwards: the database is shared.
		String id = "projection-it-first-deposit";
		this.cash.cache(List.of(new ObservedCashFlow(id, LocalDateTime.of(2020, 1, 2, 9, 0),
				CashFlowKind.DEPOSIT, "SETTLED", "test deposit", "EUR", new BigDecimal("10000"))),
				Instant.now());
		try {
			ReportTools.BuiltProjection built = this.tools.buildProjectionReport(null);
			String realized = this.tools.buildPnlReport().total();

			ReportTools.ProjectionBreakdown parts = built.breakdown();
			assertThat(parts).isNotNull();
			assertThat(parts.unavailable()).isNull();
			assertThat(new BigDecimal(parts.realized())).isEqualByComparingTo(realized);
			assertThat(new BigDecimal(parts.realized()).add(new BigDecimal(parts.unrealized()))
					.add(new BigDecimal(parts.dividendsAndInterest()))
					.add(new BigDecimal(parts.taxBookings())).add(new BigDecimal(parts.other())))
					.isEqualByComparingTo(built.lifetime());
		}
		finally {
			this.mongo.remove(Query.query(Criteria.where("_id").is(id)),
					CachedTransaction.COLLECTION);
		}
	}

	@Test
	@DisplayName("a generation costs the totals, the holdings and at most the session check")
	void readsOnlyTheTotals() {
		long before = this.client.invocationCount();

		this.tools.buildProjectionReport(null);

		// Offline, the cached ledger is fetched from the fixtures rather than the store.
		assertThat(this.client.invocationCount() - before).isLessThanOrEqualTo(5);
	}
}
