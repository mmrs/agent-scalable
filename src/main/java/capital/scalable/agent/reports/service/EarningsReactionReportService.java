package capital.scalable.agent.reports.service;

import java.util.Objects;
import java.util.stream.Stream;

import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.EarningsReactionReport;
import capital.scalable.agent.reports.model.ReportDocument;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Writes the earnings reaction report. Every figure is read from MongoDB; the only other read is
 * the cached session-mode stamp every report carries.
 *
 * <p>Built on its weekday schedule and by {@code report_earnings_reaction}, which chat is not
 * granted: the console shows the report, and a single name's last report is
 * {@code earnings_last_report}'s question.
 */
@Service
public class EarningsReactionReportService {

	private final PortfolioService portfolio;

	private final EarningsReactionService reactions;

	private final ReportDocumentService documents;

	/** Null when logos are off, or in a fixture run, where a logo fetch would be a network call. */
	private final LogoCache logos;

	public EarningsReactionReportService(PortfolioService portfolio,
			EarningsReactionService reactions, ReportDocumentService documents,
			ObjectProvider<LogoCache> logos,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		this.portfolio = portfolio;
		this.reactions = reactions;
		this.documents = documents;
		this.logos = FixtureRun.isFixtureRun(fixtures) ? null : logos.getIfAvailable();
	}

	/** How many earnings events the report measures now. Writes nothing. */
	public int events() {
		return this.reactions.build(this.portfolio.stamp()).events();
	}

	/** The report, built from the stored calendar and bars as of now. Writes nothing. */
	public ReportDocument document() {
		EarningsReactionReport report = this.reactions.build(this.portfolio.stamp());
		if (Objects.nonNull(this.logos)) {
			// One cached fetch per ISIN, ever; the console serves what is kept.
			this.logos.collect(Stream.concat(report.active().stream().map(EarningsReactionReport.Event::isin),
					report.history().stream().map(EarningsReactionReport.InstrumentHistory::isin)).toList());
		}
		return this.documents.of(report);
	}
}
