package capital.scalable.agent.mcp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.client.ScClient;

import org.springframework.beans.factory.annotation.Autowired;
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

	@Autowired
	private ReportTools tools;

	@Autowired
	private ScClient client;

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
		assertThat(Path.of(built.path())).exists();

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
		assertThat(built.thisYear().key()).isEqualTo(String.valueOf(LocalDate.now().getYear()));
		assertThat(new java.math.BigDecimal(built.thisYear().realized())).isNotNull();

		// Absent and zero are different claims here too: a period with no sales carries no row at
		// all, so "nothing sold today" cannot arrive as a flat day.
		assertThat(built.today()).as("nothing in the fixtures was sold today").isNull();
	}

	@Test
	@DisplayName("the written file is the rendered report, not an empty shell")
	void writesRealContent() throws Exception {
		String html = Files.readString(
				Path.of(this.tools.buildPnlReport().path()));

		// There is deliberately no per-sale table: the groupings reach a single day, so the
		// question it would answer is answered above it, and several hundred rows would be most
		// of the file on a phone.
		assertThat(html).contains("Realized P&amp;L").doesNotContain("Every sale");
		assertThat(html).contains("SC SESSION");

		// The sections restored under 7.62. A template can render without them and still look
		// like a report — the failure is a heading that is simply absent, which nothing else here
		// would notice.
		//
		// The two fixed tables became one table over a chosen grouping, so what is checked now is
		// that all four groupings and the running total reach the page.
		assertThat(html).contains("Over time").contains("Cumulative");
		assertThat(html).as("every grouping the page offers must carry data into the file")
				.contains("\"month\"").contains("\"year\"").contains("\"week\"").contains("\"day\"");
		assertThat(html).as("the gain alone cannot be checked without both sides of it")
				.contains("Proceeds").contains("Cost");
	}

	@Test
	@DisplayName("the browsable index is regenerated by writing a report")
	void writingAReportRefreshesTheIndex() throws Exception {
		Path report = Path.of(this.tools.buildPnlReport().path());
		// The report sits in its kind's folder; the index is one level up, at the archive root.
		Path index = report.getParent().resolveSibling("index.html");

		// Refreshed inside the archive rather than by the caller, so a tool that forgets to ask
		// cannot leave a report that exists and is unreachable from the page the user bookmarks.
		assertThat(index).exists();

		// The link carries the filename *escaped*, and that is the assertion. This report is
		// called "Realized P&L" — the one report kind whose own name contains an ampersand — so
		// an unescaped href would be malformed HTML for the file most likely to be clicked.
		//
		// Asserting the raw filename would demand the bug.
		String href = report.getParent().getFileName() + "/" + report.getFileName();
		assertThat(Files.readString(index))
				.contains("href=\"" + href.replace("&", "&amp;") + "\"")
				.doesNotContain("href=\"" + href + "\"");
	}

	@Test
	@DisplayName("a built report is findable afterwards")
	void appearsInListing() {
		this.tools.buildPnlReport();

		assertThat(this.tools.listReports()).anySatisfy(stored ->
				assertThat(stored.type()).isEqualTo("pnl"));
	}
}
