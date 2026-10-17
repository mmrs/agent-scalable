package capital.scalable.agent.reports.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.CashFlowReport;

import org.springframework.stereotype.Service;

/**
 * Writes the cash flow report from the cash store. Every figure is read from MongoDB; the only
 * other read is the cached session-mode stamp every report carries.
 *
 * <p>Not an MCP tool: chat takes its figures from {@code portfolio_cash_flow} and sends the file
 * through {@code report_send}, so this report adds nothing to the tool surface.
 */
@Service
public class CashFlowReportService {

	private final PortfolioService portfolio;

	private final CashFlowService cash;

	private final ProjectionCalculatorService projection;

	private final ReportRendererService renderer;

	private final ReportArchiveService archive;

	private final Clock clock;

	public CashFlowReportService(PortfolioService portfolio, CashFlowService cash,
			ProjectionCalculatorService projection, ReportRendererService renderer,
			ReportArchiveService archive, Clock clock, ZoneId localZone) {
		this.portfolio = portfolio;
		this.cash = cash;
		this.projection = projection;
		this.renderer = renderer;
		this.archive = archive;
		// Zoned, as every report's clock is: the date and "generated" time are civil, read by a person.
		this.clock = clock.withZone(localZone);
	}

	/** The file written, and how many movements it covers. */
	public record Built(String path, int movements) {
	}

	public Built build() {
		PortfolioService.Stamp stamp = this.portfolio.stamp();

		LocalDate today = LocalDate.now(this.clock);
		CashFlowService.Period history = this.cash.sinceFirst(today);
		// The projection's own rule over the same movements, so the two reports can only differ
		// by what it names. No trade date: completeness is not this page's question.
		CashFlowReport report = new CashFlowReport(today, LocalTime.now(this.clock),
				stamp.sessionMode(), stamp.agentMode(), history,
				this.projection.contribution(history.movements(), history.foreignCurrency(), null));
		String path = this.archive
				.write(ReportArchiveService.Kind.CASH_FLOW, today, this.renderer.render(report))
				.toString();
		return new Built(path, report.history().movements().size());
	}
}
