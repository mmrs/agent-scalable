package capital.scalable.agent.reports.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a caller contributes to a report: research the server cannot do for itself.
 *
 * <p>The split is deliberate (design D9). Figures come from the engine and are never supplied here;
 * news and earnings dates come from a host with web access and are never invented here. Neither side
 * can fill in the other's half, which is what stops a report mixing computed numbers with recalled.
 *
 * @param byIsin research keyed by instrument; an instrument absent from the map simply renders
 *     without a research section
 */
public record ReportFindings(Map<String, InstrumentFindings> byIsin) {

	public static ReportFindings none() {
		return new ReportFindings(Map.of());
	}

	public ReportFindings {
		byIsin = Map.copyOf(byIsin);
	}

	public boolean isEmpty() {
		return this.byIsin.isEmpty();
	}

	public InstrumentFindings forIsin(String isin) {
		return this.byIsin.get(isin);
	}

	/**
	 * @param lastEarnings confirmed only — an unknown date stays null rather than being estimated
	 */
	public record InstrumentFindings(
			List<NewsItem> news,
			LocalDate lastEarnings,
			LocalDate nextEarnings) {

		public InstrumentFindings {
			news = Objects.isNull(news) ? List.of() : List.copyOf(news);
		}
	}

	/**
	 * @param url every item is attributable; an item without a source is not reportable. Web
	 *     links only, for {@code MarketReport.StoryCard}'s reason: escaping does not stop a
	 *     {@code javascript:} scheme, so anything else is dropped at this boundary.
	 */
	public record NewsItem(String headline, String source, String url) {

		public NewsItem {
			url = MarketReport.webOnly(url);
		}
	}
}
