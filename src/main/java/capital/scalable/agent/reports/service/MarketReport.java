package capital.scalable.agent.reports.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

/**
 * The daily market brief.
 *
 * <p>Unlike the portfolio and P/L reports, almost nothing here is computed — the previous system
 * said so plainly: "nothing here comes from the Scalable engine except which tickers the watchlist
 * contains". So this model is entirely caller-supplied, and the server's contribution is the
 * template and the guarantee that presentation cannot drift (design D9).
 *
 * <p>Every section is optional and renders its own absence. A brief with no confirmed earnings
 * dates must say there were none rather than showing an empty table that reads as "nothing is
 * scheduled" — those are different claims.
 *
 * @param asOfNote set when markets were closed, so a stale close is never presented as live
 */
public record MarketReport(
		LocalDate date,
		LocalTime generatedAt,
		String asOfNote,
		List<IndexLevel> indices,
		List<IndexLevel> megaCaps,
		List<StoryCard> movingMarkets,
		List<StoryCard> watchlistNews,
		String sentiment,
		List<EarningsEntry> upcomingEarnings) {

	public MarketReport {
		indices = safe(indices);
		megaCaps = safe(megaCaps);
		movingMarkets = safe(movingMarkets);
		watchlistNews = safe(watchlistNews);
		upcomingEarnings = safe(upcomingEarnings);
	}

	/** Without a generation time — the dateline then states the day and omits the hour. */
	public MarketReport(LocalDate date, String asOfNote, List<IndexLevel> indices,
			List<IndexLevel> megaCaps, List<StoryCard> movingMarkets,
			List<StoryCard> watchlistNews, String sentiment,
			List<EarningsEntry> upcomingEarnings) {
		this(date, null, asOfNote, indices, megaCaps, movingMarkets, watchlistNews, sentiment,
				upcomingEarnings);
	}

	/**
	 * When this was put together.
	 *
	 * <p>A market report goes stale in minutes, so the hour is the part that matters — a reader
	 * looking at it after lunch needs to know whether it was made before the open. Omitted rather
	 * than faked when no time was supplied.
	 */
	public String dateline() {
		String when = this.generatedAt == null ? "market snapshot"
				: "generated %02d:%02d".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		// Sources rather than broker calls, because this report makes none: every figure in it was
		// researched and cited, and none of it came from the account. Counting what it is built
		// from is the same service the other two do by counting what they spent.
		int sources = (int) Stream
				.concat(this.movingMarkets.stream(), this.watchlistNews.stream())
				.filter(card -> card.url() != null && !card.url().isBlank())
				.count();
		return sources == 0 ? when + " · no broker reads"
				: "%s · %d source(s) · no broker reads".formatted(when, sources);
	}

	private static <T> List<T> safe(List<T> value) {
		return value == null ? List.of() : List.copyOf(value);
	}

	/**
	 * @param changePercent the day's move as text, since it is quoted from research rather than
	 *     computed here — formatting it as a number would imply an arithmetic this report did not do
	 */
	public record IndexLevel(String name, String level, String changePercent, String note) {
	}

	/** @param url an item without a source is not reportable */
	public record StoryCard(String headline, String summary, String source, String url) {
	}

	/**
	 * @param confirmed only confirmed dates are shown; an unconfirmed one is listed separately
	 *     rather than presented as scheduled
	 */
	public record EarningsEntry(String name, String date, String timing, boolean confirmed) {
	}

	public boolean hasIndices() {
		return !this.indices.isEmpty();
	}

	public boolean hasMegaCaps() {
		return !this.megaCaps.isEmpty();
	}

	public boolean hasMovingMarkets() {
		return !this.movingMarkets.isEmpty();
	}

	public boolean hasWatchlistNews() {
		return !this.watchlistNews.isEmpty();
	}

	public boolean hasSentiment() {
		return this.sentiment != null && !this.sentiment.isBlank();
	}

	public List<EarningsEntry> confirmedEarnings() {
		return this.upcomingEarnings.stream().filter(EarningsEntry::confirmed).toList();
	}

	public List<EarningsEntry> unconfirmedEarnings() {
		return this.upcomingEarnings.stream().filter(entry -> !entry.confirmed()).toList();
	}

	public boolean isEmpty() {
		return !hasIndices() && !hasMegaCaps() && !hasMovingMarkets() && !hasWatchlistNews()
				&& !hasSentiment() && this.upcomingEarnings.isEmpty();
	}
}
