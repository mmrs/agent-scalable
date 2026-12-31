package capital.scalable.agent.mcp;

import capital.scalable.agent.reports.ReportText;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.reports.service.ReportPageService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** The P/L tool against the shipped transaction fixtures, writing to a temporary directory. */
class PnlToolIntegrationTest extends BaseIT {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		// Never the real output/ directory: a test must not leave fixture briefs beside real ones.
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	/** In the year of the fixtures' last sales, and in none of their weeks. */
	@TestBean
	private Clock clock;

	static Clock clock() {
		return Clock.fixed(Instant.parse("2026-12-30T12:00:00Z"), ZoneOffset.UTC);
	}

	@Autowired
	private ReportTools tools;

	@Autowired
	private ScClient client;

	@Autowired
	private ReportPageService pages;

	@Test
	@DisplayName("the report reads no position — the ledger is the store, and it shows none")
	void readsNoPositions() {
		// It used to take a full snapshot: holdings, watchlist, overview and cash-breakdown, four
		// broker reads for a configured currency and two badges. That cost is what kept the report
		// to once a day.
		long before = this.client.invocationCount();

		this.tools.buildPnlReport();

		// Two here, none in production. The suite runs offline, and cachedForLedger routes
		// offline through fetch by design — a fixture is a recorded envelope, not a cache.
		//
		// Online it reads the store the 10-minute sync keeps warm, and the session check is
		// served from the shared cache the monitor refreshes every minute.
		assertThat(this.client.invocationCount() - before)
				.as("a P/L run costs the session check, plus the fixture envelope when offline")
				.isLessThanOrEqualTo(2);
	}

	@Test
	@DisplayName("the P/L report is built from the real transaction fixtures")
	void buildsFromFixtures() {
		ReportTools.BuiltPnl built = this.tools.buildPnlReport();

		assertThat(built.sales()).isPositive();
		assertThat(built.currency()).isNotBlank();

		// The year split exists so a per-sale withholding display can be compared against the
		// net total. The halves must carry their signs: a positive "loss" would silently flip
		// that comparison rather than fail it.
		assertThat(new java.math.BigDecimal(built.yearGrossGains())).isNotNegative();
		assertThat(new java.math.BigDecimal(built.yearGrossLosses())).isNotPositive();

		// The period figures exist for chat, which reads this record and never the file.
		//
		// Asserted against the fixture's own dates rather than conditionally: the shipped
		// transactions end in 2026-07-29, so day and week are null on any real run and the year
		// is not.
		//
		// A conditional check would pass over a Period.from that had regressed to null for every
		// period, which is exactly the regression worth catching.
		assertThat(built.thisYear()).as("the fixtures' last sales are in this report's year")
				.isNotNull();
		assertThat(built.thisYear().sales()).isPositive();
		assertThat(built.thisYear().key()).isEqualTo("2026");
		assertThat(new java.math.BigDecimal(built.thisYear().realized())).isNotNull();

		// Absent and zero are different claims here too: a period with no sales carries no row at
		// all, so "nothing sold today" cannot arrive as a flat day.
		assertThat(built.today()).as("nothing in the fixtures was sold today").isNull();
	}

	@Test
	@DisplayName("the page is the rendered report, not an empty shell, and the tool writes no file")
	void rendersRealContent() throws Exception {
		this.tools.buildPnlReport();
		String text = ReportText.of(this.pages.pnlDocument());

		// There is deliberately no per-sale table: the groupings reach a single day, so the
		// question it would answer is answered above it, and several hundred rows would be most
		// of the page on a phone.
		assertThat(text).contains("Realized P&L").doesNotContain("Every sale");
		assertThat(text).as("a console page, not a report file: no mode badges").doesNotContain("SC SESSION");

		// The sections restored under 7.62. A template can render without them and still look
		// like a report — the failure is a heading that is simply absent.
		assertThat(text).contains("Over time").contains("Cumulative");
		assertThat(text).as("every grouping the page offers must carry data")
				.contains("\nmonth\n", "\nyear\n", "\nweek\n", "\nday\n");
		assertThat(text).as("the gain alone cannot be checked without both sides of it")
				.contains("Proceeds").contains("Cost");
		try (var files = Files.list(output)) {
			assertThat(files.toList()).as("building the figures writes nothing").isEmpty();
		}
	}
}
