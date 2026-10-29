package capital.scalable.agent.reports.service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.reports.model.EarningsReactionReport;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Writes the earnings reaction report. Every figure is read from MongoDB; the only other read is
 * the cached session-mode stamp every report carries.
 *
 * <p>Built on its weekday schedule and by {@code report_earnings_reaction}, which chat is not
 * granted: chat sends the file through {@code report_send}, and a single name's last report is
 * {@code earnings_last_report}'s question.
 */
@Service
public class EarningsReactionReportService {

	private final PortfolioService portfolio;

	private final EarningsReactionService reactions;

	private final ReportRendererService renderer;

	private final ReportArchiveService archive;

	/** Null when logos are off, or in a fixture run, where a logo fetch would be a network call. */
	private final LogoCache logos;

	public EarningsReactionReportService(PortfolioService portfolio,
			EarningsReactionService reactions, ReportRendererService renderer,
			ReportArchiveService archive, ObjectProvider<LogoCache> logos,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		this.portfolio = portfolio;
		this.reactions = reactions;
		this.renderer = renderer;
		this.archive = archive;
		this.logos = FixtureRun.isFixtureRun(fixtures) ? null : logos.getIfAvailable();
	}

	/** The file written, and how many reports it measures. */
	public record Built(String path, int events) {
	}

	public Built build() {
		EarningsReactionReport report = this.reactions.build(this.portfolio.stamp());
		// The pattern is all literal, so the date names nothing and the one file is rewritten.
		LocalDate day = report.date();
		String path = this.archive.write(ReportArchiveService.Kind.EARNINGS_REACTION, day,
				this.renderer.render(report, logosFor(report))).toString();
		return new Built(path, report.events());
	}

	/** ISIN → data URI for every row's instrument; one cached fetch per ISIN, ever. */
	private Map<String, String> logosFor(EarningsReactionReport report) {
		if (Objects.isNull(this.logos)) {
			return Map.of();
		}
		Set<String> isins = new LinkedHashSet<>();
		report.active().forEach(event -> isins.add(event.isin()));
		report.history().forEach(group -> isins.add(group.isin()));
		Map<String, String> out = new HashMap<>();
		isins.stream().filter(Objects::nonNull).forEach(isin ->
				this.logos.dataUriFor(isin).ifPresent(uri -> out.put(isin, uri)));
		return out;
	}
}
