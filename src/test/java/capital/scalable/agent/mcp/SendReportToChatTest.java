package capital.scalable.agent.mcp;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.reports.service.ReportArchiveService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sending a built report to the chat.
 *
 * <p>The tool takes a <em>kind</em> and never a path. That is the whole security argument: a chat
 * answer is written by a model reading untrusted text, and a path parameter would make "upload
 * this file to Telegram" reachable from anything that model could be talked into.
 *
 * <p>These cases pin the resolution to the archive.
 */
class SendReportToChatTest extends BaseIT {

	@TempDir
	static Path output;

	@DynamicPropertySource
	static void reportDirectory(DynamicPropertyRegistry registry) {
		registry.add("agent.reports.output-dir", () -> output.toString());
	}

	@Autowired
	private ReportTools tools;

	@Autowired
	private ReportArchiveService archive;

	/** Records what it was handed rather than reaching Telegram. */
	private static final class CapturingDelivery extends AlertDeliveryService {

		private final List<Path> sent = new ArrayList<>();

		CapturingDelivery() {
			super(null, null, null, "chat", "EUR", null);
		}

		@Override
		public Result deliverReport(Path file, String caption) {
			this.sent.add(file);
			return new Result(1, 0);
		}
	}

	private ReportTools withDelivery(CapturingDelivery delivery) {
		return new ReportTools(null, null, this.archive, Clock.systemUTC(), null, null, null, null,
				null, delivery);
	}

	@Test
	@DisplayName("an unknown kind is refused by name rather than guessed at")
	void unknownKind() {
		ReportTools.SentReport result = withDelivery(new CapturingDelivery())
				.sendReport("holdings", null);

		assertThat(result.sent()).isZero();
		assertThat(result.reason())
				.contains("portfolio, pnl, volume, projection, cash_flow, market, alerts or "
						+ "earnings_reaction");
	}

	@Test
	@DisplayName("no cash flow report yet says it is scheduled, never to build it")
	void cashFlowHasNoBuilder() {
		ReportTools.SentReport result = withDelivery(new CapturingDelivery())
				.sendReport("cash flow", null);

		assertThat(result.kind()).isEqualTo("cash_flow");
		assertThat(result.sent()).isZero();
		assertThat(result.reason()).contains("its own weekday schedule")
				.doesNotContain("Build it first");
	}

	@Test
	@DisplayName("the newest cash flow report is sent, whichever way the kind is spelled")
	void sendsTheCashFlowReport() {
		this.archive.write(ReportArchiveService.Kind.CASH_FLOW, LocalDate.of(2026, 10, 16),
				"<html>cash</html>");
		CapturingDelivery delivery = new CapturingDelivery();

		ReportTools.SentReport result = withDelivery(delivery).sendReport("cash-flow", null);

		assertThat(result.sent()).isEqualTo(1);
		assertThat(delivery.sent.get(0).getFileName().toString())
				.isEqualTo("20261016 - Cash Flow.html");
	}

	@Test
	@DisplayName("the rolling earnings reaction file is sent, and a date for it is refused")
	void sendsTheEarningsReactionReport() {
		this.archive.write(ReportArchiveService.Kind.EARNINGS_REACTION, LocalDate.of(2026, 10, 16),
				"<html>reaction</html>");
		CapturingDelivery delivery = new CapturingDelivery();

		ReportTools.SentReport sent = withDelivery(delivery).sendReport("earnings reaction", null);
		ReportTools.SentReport dated = withDelivery(delivery)
				.sendReport("earnings_reaction", "2026-10-15");

		assertThat(sent.sent()).isEqualTo(1);
		assertThat(delivery.sent).singleElement().satisfies(path ->
				assertThat(path.getFileName().toString()).isEqualTo("Earnings Reaction.html"));
		assertThat(dated.sent()).isZero();
		assertThat(dated.reason()).contains("one rolling file");
	}

	@Test
	@DisplayName("an unwritten earnings reaction report points at its schedule, not at a builder")
	void earningsReactionNotYetWritten() {
		ReportTools.SentReport result = withDelivery(new CapturingDelivery())
				.sendReport("earnings_reaction", null);

		assertThat(result.reason()).contains("its own weekday schedule")
				.doesNotContain("Build it first");
	}

	@Test
	@DisplayName("a kind with nothing built says so, and says to build it first")
	void nothingBuilt() {
		ReportTools.SentReport result = withDelivery(new CapturingDelivery())
				.sendReport("market", null);

		assertThat(result.sent()).isZero();
		assertThat(result.reason()).contains("Build it first");
	}

	@Test
	@DisplayName("the newest report of the kind is what goes, and it is the file on disk")
	void sendsNewest() {
		this.tools.buildPnlReport();
		CapturingDelivery delivery = new CapturingDelivery();

		ReportTools.SentReport result = withDelivery(delivery).sendReport("pnl", null);

		assertThat(result.sent()).isEqualTo(1);
		assertThat(delivery.sent).hasSize(1);
		// The archive's own file, not a name assembled by the tool.
		assertThat(delivery.sent.get(0)).isEqualTo(this.archive.list(ReportArchiveService.Kind.PNL)
				.get(0).path());
	}

	@Test
	@DisplayName("a date with no report is refused rather than falling back to the newest")
	void missingDateDoesNotFallBack() {
		this.tools.buildPnlReport();
		CapturingDelivery delivery = new CapturingDelivery();

		ReportTools.SentReport result = withDelivery(delivery).sendReport("pnl", "2020-01-01");

		// Falling back would send a report for a different day than the one asked for, which is
		// the one failure the user cannot see from the message.
		assertThat(result.sent()).isZero();
		assertThat(delivery.sent).isEmpty();
		assertThat(result.reason()).contains("2020-01-01");
	}

	@Test
	@DisplayName("an unparseable date is refused rather than treated as absent")
	void badDate() {
		ReportTools.SentReport result = withDelivery(new CapturingDelivery())
				.sendReport("pnl", "yesterday");

		assertThat(result.sent()).isZero();
		assertThat(result.reason()).contains("Not a date");
	}

	@Test
	@DisplayName("no chat channel is reported, not thrown")
	void noDelivery() {
		ReportTools noChannel = new ReportTools(null, null, this.archive, Clock.systemUTC(), null,
				null, null, null, null);

		assertThat(noChannel.sendReport("pnl", null).reason())
				.contains("No delivery channel");
	}
}
