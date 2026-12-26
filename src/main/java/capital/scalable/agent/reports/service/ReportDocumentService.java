package capital.scalable.agent.reports.service;

import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.model.CashFlowReport;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.PortfolioBrief;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ProjectionReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocuments;
import capital.scalable.agent.reports.model.VolumeReport;

/** Turns each report into the document the console's app draws. */
@Service
public class ReportDocumentService {

	/** Read on each call, so a changed page size applies to the next report. */
	private final Supplier<AgentProperties> properties;

	public ReportDocumentService(Supplier<AgentProperties> properties) {
		this.properties = properties;
	}

	/** One setting for every table, so the reports agree on it. */
	private int pageSize() {
		return this.properties.get().reports().tablePageSize();
	}

	public ReportDocument of(PnlReport report) {
		return ReportDocuments.pnl(report, pageSize());
	}

	public ReportDocument of(VolumeReport report) {
		return ReportDocuments.volume(report, pageSize());
	}

	public ReportDocument of(CashFlowReport report) {
		return ReportDocuments.cashFlow(report, pageSize());
	}

	public ReportDocument of(ProjectionReport report) {
		return ReportDocuments.projection(report, pageSize());
	}

	public ReportDocument of(EarningsReactionReport report) {
		return ReportDocuments.earningsReaction(report, pageSize());
	}

	public ReportDocument of(AlertJournalReport report) {
		return ReportDocuments.alerts(report, pageSize());
	}

	public ReportDocument of(MarketReport report) {
		return ReportDocuments.market(report, pageSize());
	}

	public ReportDocument of(PortfolioReport report) {
		return ReportDocuments.portfolio(report, pageSize());
	}

	public ReportDocument of(PortfolioBrief brief) {
		return ReportDocuments.brief(brief, pageSize());
	}
}
