package capital.scalable.agent.reports.service;

import java.util.Map;

import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.PortfolioReport;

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

	static final String MARKET_TEMPLATE = "market-report";

	private final TemplateEngine engine;

	public ReportRendererService(TemplateEngine engine) {
		this.engine = engine;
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
		return render(report, logos, false);
	}

	/**
	 * @param watchlistDayChange whether the watchlist table carries its day-change column. A
	 *     variable rather than a report field for the same reason as the logos: it is a decision
	 *     about what to draw, not a finding, and the record is what tests assert against.
	 */
	public String render(PortfolioReport report, Map<String, String> logos,
			boolean watchlistDayChange) {
		Context context = new Context();
		context.setVariable("report", report);
		context.setVariable("logos", logos);
		context.setVariable("watchlistDayChange", watchlistDayChange);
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
		return this.engine.process(PNL_TEMPLATE, context);
	}

	public String render(MarketReport report) {
		Context context = new Context();
		context.setVariable("report", report);
		return this.engine.process(MARKET_TEMPLATE, context);
	}

}
