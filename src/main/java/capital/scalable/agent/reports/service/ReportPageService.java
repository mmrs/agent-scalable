package capital.scalable.agent.reports.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.stream.Stream;

import capital.scalable.agent.broker.service.TradeNormaliserService;
import capital.scalable.agent.cash.service.ProjectionService;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.engine.service.RealizedLedgerService;
import capital.scalable.agent.income.repository.IncomeHistoryRepository;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.PnlReport;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ProjectionReport;
import capital.scalable.agent.reports.model.VolumeReport;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The deterministic reports as models and as documents, built from the stores on every call. No broker
 * call and no file: the console renders these when a page is opened.
 */
@Service
public class ReportPageService {

	private final PortfolioService portfolio;

	private final TradeNormaliserService trades;

	private final RealizedLedgerService ledger;

	private final IncomeHistoryRepository income;

	private final ProjectionService projection;

	private final ReportDocumentService documents;

	/** Null in a fixture run, where fetching a logo would be a network call. */
	private final LogoCache logos;

	private final Clock clock;

	public ReportPageService(PortfolioService portfolio, TradeNormaliserService trades,
			RealizedLedgerService ledger, IncomeHistoryRepository income, ProjectionService projection,
			ReportDocumentService documents, ObjectProvider<LogoCache> logos,
			@Value("${agent.broker.fixtures:}") String fixtures, Clock clock, ZoneId localZone) {
		this.portfolio = portfolio;
		this.trades = trades;
		this.ledger = ledger;
		this.income = income;
		this.projection = projection;
		this.documents = documents;
		this.logos = FixtureRun.isFixtureRun(fixtures) ? null : logos.getIfAvailable();
		// Zoned, as every report's clock is: the date and "generated" time are civil, read by a person.
		this.clock = clock.withZone(localZone);
	}

	public PnlReport pnl() {
		PortfolioService.Stamp stamp = this.portfolio.stamp();
		TradeNormaliserService.CachedLedger cached = this.trades.cachedForLedger();
		RealizedLedgerService.Report report = this.ledger.compute(cached.trades(), stamp.currency(),
				cached.taxes());
		return PnlReport.from(LocalDate.now(this.clock), LocalTime.now(this.clock), stamp.sessionMode(),
				stamp.agentMode(), report, this.income.all(), 0, cached.foreignCurrency());
	}

	public ReportDocument pnlDocument() {
		PnlReport pnl = pnl();
		collectLogos(pnl);
		return this.documents.of(pnl);
	}

	public VolumeReport volume() {
		PortfolioService.Stamp stamp = this.portfolio.stamp();
		return VolumeReport.from(LocalDate.now(this.clock), LocalTime.now(this.clock), stamp.currency(),
				stamp.sessionMode(), stamp.agentMode(), this.trades.cachedForLedger(), 0);
	}

	public ReportDocument volumeDocument() {
		return this.documents.of(volume());
	}

	/** The projection with no monthly contribution, which is what a page always shows. */
	public ReportDocument projectionDocument() {
		LocalDate today = LocalDate.now(this.clock);
		ProjectionService.Generated generated = this.projection.generate(today, null);
		return this.documents.of(new ProjectionReport(today, LocalTime.now(this.clock),
				generated.stamp().sessionMode(), generated.stamp().agentMode(), generated.projection(), 0,
				generated.history(), generated.check()));
	}

	/** Keeps a logo for each name the P&amp;L lists, for the console to serve; a miss is left without one. */
	private void collectLogos(PnlReport pnl) {
		if (Objects.nonNull(this.logos)) {
			this.logos.collect(Stream.concat(pnl.byInstrument().stream().map(PnlReport.ByInstrument::isin),
					pnl.currentYearLosses().stream().map(PnlReport.YearLoss::isin)).toList());
		}
	}
}
