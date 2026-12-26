package capital.scalable.agent.console.controller;

import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import capital.scalable.agent.holdings.service.HoldingsBrowserService;
import capital.scalable.agent.reports.service.AlertJournalReportService;
import capital.scalable.agent.reports.service.BriefDocuments;
import capital.scalable.agent.reports.service.CashFlowReportService;
import capital.scalable.agent.reports.service.EarningsReactionReportService;
import capital.scalable.agent.reports.service.ReportPageService;
import capital.scalable.agent.transactions.service.TransactionBrowserService;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.stereotype.Controller;
import org.springframework.web.server.ResponseStatusException;
import capital.scalable.agent.reports.model.ReportDocument;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The deterministic reports, built from the stored data on each request. Writes no file and asks the
 * broker nothing; each says when the data it is built from was last read.
 */
@Controller
public class ReportPagesController {

	/** One entry on the reports list. */
	public record Page(String icon, String title, String about, String path) {
	}

	/** @param synced when the broker data behind the report was last read; empty where there is none */
	public record Shown(@JsonUnwrapped ReportDocument document, String synced) {
	}

	private static final List<Page> PAGES = List.of(
			new Page("🧭", "Portfolio overview", "Value, holdings, signals, watchlist and coming earnings as they stand now.",
					"/console/reports/portfolio"),
			new Page("💶", "Realized P&L", "Every sale matched against the oldest open purchases, with income and tax.",
					"/console/reports/pnl"),
			new Page("🔁", "Trading volume", "How much was bought and sold, by day, week, month and year.",
					"/console/reports/volume"),
			new Page("💸", "Cash flow", "What went into and out of the account, by period.",
					"/console/reports/cash-flow"),
			new Page("📈", "Projection", "Net contribution, lifetime profit and where the account could go.",
					"/console/reports/projection"),
			new Page("📅", "Earnings reaction", "The price change after each stored earnings report.",
					"/console/reports/earnings-reaction"),
			new Page("💼", "Portfolio brief", "Each run's news on your holdings, with that day's price change.",
					"/console/research/portfolio"),
			new Page("🌍", "Market brief", "Indices, movers and watchlist news from the daily run.",
					"/console/research/market"),
			new Page("🔔", "Alert journal", "Each day's alerts as they were sent.", "/console/reports/alerts"));

	private final ReportPageService pages;

	private final CashFlowReportService cashFlow;

	private final EarningsReactionReportService reactions;

	private final AlertJournalReportService alerts;

	private final BriefDocuments briefs;

	private final HoldingsBrowserService holdings;

	private final TransactionBrowserService transactions;

	public ReportPagesController(ReportPageService pages, CashFlowReportService cashFlow,
			EarningsReactionReportService reactions, AlertJournalReportService alerts, BriefDocuments briefs,
			HoldingsBrowserService holdings, TransactionBrowserService transactions) {
		this.pages = pages;
		this.cashFlow = cashFlow;
		this.reactions = reactions;
		this.alerts = alerts;
		this.briefs = briefs;
		this.holdings = holdings;
		this.transactions = transactions;
	}

	/** Every report the app lists, in its order; a path is the page's address under the console. */
	@GetMapping("/console/api/reports")
	@ResponseBody
	List<Page> data() {
		return PAGES;
	}

	/** The earlier address of the list, and where a sign-in lands; the page is in the app now. */
	@GetMapping("/console/reports")
	String landing(HttpServletRequest request) {
		return AppController.moved(request, "reports");
	}

	@GetMapping("/console/reports/{page}")
	String one(@PathVariable String page, HttpServletRequest request) {
		return AppController.moved(request, "reports", page);
	}

	/**
	 * One report as the app draws it, built from the stores on each request.
	 *
	 * @param day the alert journal's day, today where absent; the other reports take none
	 */
	@GetMapping("/console/api/reports/{page}")
	@ResponseBody
	Shown shown(@PathVariable String page,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
		return new Shown("alerts".equals(page) && Objects.nonNull(day) ? this.alerts.document(day)
				: document(page), Objects.toString(synced(page), ""));
	}

	/** When what the report is built from was last read; the older read where it needs both. */
	private Instant synced(String page) {
		return switch (page) {
			case "pnl", "volume", "cash-flow" -> this.transactions.lastSynced();
			case "portfolio", "earnings-reaction" -> this.holdings.lastSynced();
			case "projection" -> older(this.holdings.lastSynced(), this.transactions.lastSynced());
			default -> null;
		};
	}

	/** Null when either was never read: the report then rests on something with no known age. */
	private static Instant older(Instant one, Instant other) {
		if (Objects.isNull(one) || Objects.isNull(other)) {
			return null;
		}
		return one.isBefore(other) ? one : other;
	}

	ReportDocument document(String page) {
		return switch (page) {
			case "portfolio" -> this.briefs.overview();
			case "pnl" -> this.pages.pnlDocument();
			case "volume" -> this.pages.volumeDocument();
			case "cash-flow" -> this.cashFlow.document();
			case "projection" -> this.pages.projectionDocument();
			case "earnings-reaction" -> this.reactions.document();
			case "alerts" -> this.alerts.document();
			default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		};
	}

	/** Where each report was a page of its own HTML; the app draws it now. */
	@GetMapping({ "/console/reports/pnl/content", "/console/reports/volume/content",
			"/console/reports/cash-flow/content", "/console/reports/projection/content",
			"/console/reports/earnings-reaction/content", "/console/reports/alerts/content" })
	String content(HttpServletRequest request) {
		String[] parts = request.getRequestURI().split("/");
		return AppController.moved(request, "reports", parts[parts.length - 2]);
	}
}
