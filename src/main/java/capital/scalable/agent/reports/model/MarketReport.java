package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.util.StringUtils;

/**
 * The daily market brief.
 *
 * <p>Unlike the portfolio and P/L reports, almost nothing here is computed — the previous system said
 * so plainly: "nothing here comes from the Scalable engine except which tickers the watchlist
 * contains". The model is caller-supplied; the server contributes the template and its fixed form (D9).
 *
 * <p>Every section is optional and renders its own absence. Upcoming earnings are the one part the
 * server supplies, from its stored calendar, in the same form as the portfolio brief's.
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
		List<UpcomingEarnings> upcomingEarnings,
		/** How many days ahead the stored calendar was read; null when no calendar was wired. */
		Integer earningsDays,
		/** Why the stored calendar may be missing names, or null when its last sweep saw them all. */
		String earningsCaveat) {

	/** With no stored calendar behind it — the brief then has no earnings section. */
	public MarketReport(LocalDate date, LocalTime generatedAt, String asOfNote,
			List<IndexLevel> indices, List<IndexLevel> megaCaps, List<StoryCard> movingMarkets,
			List<StoryCard> watchlistNews, String sentiment) {
		this(date, generatedAt, asOfNote, indices, megaCaps, movingMarkets, watchlistNews,
				sentiment, List.of(), null, null);
	}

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
			List<StoryCard> watchlistNews, String sentiment) {
		this(date, null, asOfNote, indices, megaCaps, movingMarkets, watchlistNews, sentiment);
	}

	/**
	 * When this was researched: it is stored once, so unlike the other reports its hour matters.
	 *
	 * <p>A market report goes stale in minutes, so the hour is the part that matters — a reader
	 * looking at it after lunch needs to know whether it was made before the open. Omitted rather
	 * than faked when no time was supplied.
	 */
	public String dateline() {
		String when = Objects.isNull(this.generatedAt) ? "market snapshot"
				: "researched %02d:%02d".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		// Sources rather than broker calls, because this report makes none: every figure in it was
		// researched and cited, and none of it came from the account. Counting what it is built
		// from is the same service the other two do by counting what they spent.
		int sources = (int) Stream
				.concat(this.movingMarkets.stream(), this.watchlistNews.stream())
				.filter(card -> StringUtils.hasText(card.url()))
				.count();
		return sources == 0 ? when
				: "%s · %d source(s)".formatted(when, sources);
	}

	private static <T> List<T> safe(List<T> value) {
		return Objects.isNull(value) ? List.of() : List.copyOf(value);
	}

	/**
	 * @param changePercent the day's move as text, since it is quoted from research rather than
	 *     computed here — formatting it as a number would imply an arithmetic this report did not do
	 */
	public record IndexLevel(String name, String level, String changePercent, String note) {
	}

	/**
	 * @param sentiment the researcher's word for it, read through {@link NewsSentiment#of}
	 * @param url an item without a source is not reportable. Web links only: the address came
	 *     from researching the open web, and escaping does not stop a {@code javascript:}
	 *     scheme — anything else is dropped here, the boundary every template sits behind.
	 */
	public record StoryCard(String headline, String summary, String source, String url,
			@McpToolParam(description = "POSITIVE, NEGATIVE or NEUTRAL: for a company, what the news means "
					+ "for it; for a market story, for stocks as a whole. NEUTRAL when mixed or unclear",
					required = false)
			String sentiment) {

		public StoryCard {
			url = webOnly(url);
		}
	}

	/** The given address when it is http(s), and null — no link — for every other scheme. */
	static String webOnly(String url) {
		if (Objects.isNull(url)) {
			return null;
		}
		String trimmed = url.strip();
		String scheme = trimmed.toLowerCase(Locale.ROOT);
		return scheme.startsWith("https://") || scheme.startsWith("http://") ? trimmed : null;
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
		return StringUtils.hasText(this.sentiment);
	}

	/** Whether the list came from the stored calendar, so an empty one can be said in words. */
	public boolean hasEarningsCalendar() {
		return Objects.nonNull(this.earningsDays);
	}

	/** Said in words when the calendar was read in full and nothing falls in the window. */
	public boolean isQuietEarnings() {
		return hasEarningsCalendar() && this.upcomingEarnings.isEmpty()
				&& Objects.isNull(this.earningsCaveat);
	}

	/** Whether no research arrived. The stored calendar's dates are not research. */
	public boolean isEmpty() {
		return !hasIndices() && !hasMegaCaps() && !hasMovingMarkets() && !hasWatchlistNews()
				&& !hasSentiment();
	}
}
