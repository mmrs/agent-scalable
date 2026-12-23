package capital.scalable.agent.schedule.service;

import java.util.stream.Collectors;
import java.util.Set;
import java.util.Objects;
import java.time.Clock;
import java.time.Instant;

import capital.scalable.agent.ingest.model.DataStored;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.portfolio.service.AccountValueCaptureService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.service.PriceCaptureService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Keeps what the pages read from a stored snapshot: the day's price bars, its account value and the
 * open positions. Run after every snapshot read, whoever asked for it, so a page never shows a
 * fresh read time beside older figures.
 *
 * <p>Never throws. Alerts are the reason the monitor exists and these are a by-product of it: a
 * database hiccup must cost a row of history, not a delivery.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SnapshotCaptureService {

	private final PortfolioService portfolio;

	private final PriceCaptureService prices;

	private final AccountValueCaptureService accountValue;

	private final PositionCaptureService positions;

	private final MarketHoursService hours;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	/** Captures from the snapshot as it is stored now, for a read made outside a monitor cycle. */
	public void captureStored() {
		try {
			capture(this.portfolio.snapshot());
		}
		catch (RuntimeException ex) {
			log.warn("Snapshot capture skipped: {}", ex.getMessage());
		}
	}

	public void capture(PortfolioService.Snapshot snapshot) {
		Instant now = this.clock.instant();
		attempt("Price", () -> this.prices.capture(snapshot.holdings(), snapshot.watchlist(), now));
		// A day the exchange never opens has no row of its own: its total is the last trading day's.
		if (this.hours.isTradingDay(this.hours.dayOf(now))) {
			attempt("Account value", () -> this.accountValue.capture(snapshot.currency(), snapshot.totalValue(),
					snapshot.cash(), now));
		}
		attempt("Position", () -> this.positions.capture(snapshot.holdings(), unpricedHoldings(snapshot),
				isComplete(snapshot), now));
		// Again, though the ingest said so: a page reads the prices and positions kept just now.
		this.events.publishEvent(new DataStored(IngestDataset.SNAPSHOT));
	}

	/** The unpriced names that are held: an issue names each, while an unpriced watched name raises none. */
	private static Set<String> unpricedHoldings(PortfolioService.Snapshot snapshot) {
		return snapshot.unpricedIsins().stream()
				.filter(isin -> snapshot.issues().stream().anyMatch(issue -> issue.contains(isin)))
				.collect(Collectors.toSet());
	}

	/**
	 * Whether a holding missing from this read is evidence that it was sold. No holdings beside a
	 * watchlist is the broker misreporting, unless its total is the cash alone.
	 */
	private static boolean isComplete(PortfolioService.Snapshot snapshot) {
		// An unpriced holding is named, so it hides no sale; any other issue may.
		if (!snapshot.issues().stream().allMatch(issue -> snapshot.unpricedIsins().stream().anyMatch(issue::contains))) {
			return false;
		}
		boolean isAllCash = Objects.nonNull(snapshot.totalValue()) && Objects.nonNull(snapshot.cash())
				&& snapshot.totalValue().compareTo(snapshot.cash()) == 0;
		return !snapshot.holdings().isEmpty() || isAllCash
				|| (snapshot.watchlist().isEmpty() && snapshot.unpricedIsins().isEmpty());
	}

	private static void attempt(String what, Runnable capture) {
		try {
			capture.run();
		}
		catch (RuntimeException ex) {
			log.warn("{} capture skipped: {}", what, ex.getMessage());
		}
	}
}
