package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * One run's research on the holdings, with how far each name's price moved that day.
 *
 * <p>The news and its sources come from the run, the move from the stored closes, so neither can fill
 * in the other's half. Nothing here is read as of now: an old brief keeps saying what it said.
 *
 * @param model what wrote it, or null for a run nobody scheduled
 * @param isResearched false when the run supplied no research at all, which is not a search that found nothing
 * @param movedFrom the day the moves are measured from, or null where no move is known
 */
public record PortfolioBrief(LocalDate day, LocalDateTime researchedAt, String model, boolean isResearched,
		LocalDate movedFrom, List<Item> items) {

	public PortfolioBrief {
		items = List.copyOf(items);
	}

	/**
	 * @param move that day's change in percent, or null when it is not known
	 * @param nextEarnings confirmed only: an unknown date stays null rather than being estimated
	 */
	public record Item(String isin, String name, BigDecimal move, List<NewsItem> news, LocalDate nextEarnings) {

		public Item {
			news = Objects.isNull(news) ? List.of() : List.copyOf(news);
		}
	}

	/**
	 * @param sentiment null for an item stored without one
	 * @param url every item is attributable; an item without a source is not reportable. Web links
	 *     only, for {@code MarketReport.StoryCard}'s reason: escaping does not stop a
	 *     {@code javascript:} scheme, so anything else is dropped at this boundary.
	 */
	public record NewsItem(String headline, String source, String url, NewsSentiment sentiment) {

		public NewsItem {
			url = MarketReport.webOnly(url);
		}
	}

	/** "researched 21.12.2026 16:30 · gemini-4-hydrogen". */
	public String dateline() {
		return "researched %s %02d:%02d".formatted(ReportStamps.day(this.researchedAt.toLocalDate()),
				this.researchedAt.getHour(), this.researchedAt.getMinute())
				+ (Objects.isNull(this.model) ? "" : " · " + this.model);
	}
}
