package capital.scalable.agent.reports.service;

import java.util.Map;
import java.util.function.Supplier;

import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.reports.model.AlertJournalReport;
import capital.scalable.agent.reports.model.CashFlowReport;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ProjectionReport;
import capital.scalable.agent.reports.model.VolumeReport;

import org.springframework.stereotype.Service;

/**
 * Renders a brief from a template the caller never sees.
 *
 * <p>The old system asked a model to copy an HTML file and substitute values, keeping the styling
 * byte-identical by politeness. Here the template is code: versioned with the application, not
 * suppliable through the API, and producing the same presentation every run by construction (D9).
 */
@Service
public class ReportRendererService {

	static final String PORTFOLIO_TEMPLATE = "portfolio-brief";

	static final String PNL_TEMPLATE = "pnl-report";

	static final String VOLUME_TEMPLATE = "volume-report";

	static final String CASH_FLOW_TEMPLATE = "cash-flow-report";

	static final String PROJECTION_TEMPLATE = "projection-report";

	static final String MARKET_TEMPLATE = "market-report";

	static final String ALERTS_TEMPLATE = "alert-journal";

	static final String EARNINGS_REACTION_TEMPLATE = "earnings-reaction-report";

	private final TemplateEngine engine;

	/** Read at each render, so a changed page size applies to the next report. */
	private final Supplier<AgentProperties> properties;

	public ReportRendererService(TemplateEngine engine, Supplier<AgentProperties> properties) {
		this.engine = engine;
		this.properties = properties;
	}

	/**
	 * How many rows a table opens on. Configured rather than written into the templates: it is a
	 * tunable, and the three reports have to agree on it.
	 */
	private int pageSize() {
		return this.properties.get().reports().tablePageSize();
	}

	public String render(PortfolioReport report) {
		return render(report, Map.of());
	}

	/**
	 * @param logos ISIN → data URI, already fetched; the template shows a logo when its ISIN is
	 *     present and omits the img otherwise. A separate variable rather than a report field:
	 *     logos are presentation, and the report record is what tests and tools assert against.
	 */
	public String render(PortfolioReport report, Map<String, String> logos) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("logos", logos);
		context.setVariable("pageSize", pageSize());
		return this.engine.process(PORTFOLIO_TEMPLATE, context);
	}

	public String render(PnlReport report) {
		return render(report, Map.of());
	}

	/** @param logos ISIN → data URI, on the same terms as the brief's: presentation, not findings. */
	public String render(PnlReport report, Map<String, String> logos) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("logos", logos);
		context.setVariable("pageSize", pageSize());
		return this.engine.process(PNL_TEMPLATE, context);
	}

	public String render(VolumeReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("pageSize", pageSize());
		return this.engine.process(VOLUME_TEMPLATE, context);
	}

	public String render(CashFlowReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("pageSize", pageSize());
		return this.engine.process(CASH_FLOW_TEMPLATE, context);
	}

	public String render(ProjectionReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		return this.engine.process(PROJECTION_TEMPLATE, context);
	}

	public String render(MarketReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		// Set although this template carries no paged table yet: the fragment reads the size as a
		// parameter, and a render path that omits it disables paging silently rather than loudly.
		context.setVariable("pageSize", pageSize());
		return this.engine.process(MARKET_TEMPLATE, context);
	}

	public String render(EarningsReactionReport report) {
		return render(report, Map.of());
	}

	/** @param logos ISIN → data URI, on the brief's terms: presentation, not findings. */
	public String render(EarningsReactionReport report, Map<String, String> logos) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("logos", logos);
		return this.engine.process(EARNINGS_REACTION_TEMPLATE, context);
	}

	/** No page size: the journal is a day's cycles, and a day does not grow a table worth paging. */
	public String render(AlertJournalReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		return this.engine.process(ALERTS_TEMPLATE, context);
	}

}
