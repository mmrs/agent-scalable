package capital.scalable.agent.reports;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.reports.model.MarketReport;
import capital.scalable.agent.reports.model.PortfolioBrief;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A report link is a web address or it is nothing.
 *
 * <p>The URLs come from researching the open web, and escaping does not stop a
 * {@code javascript:} scheme — the rendered report is opened in the user's own browser.
 *
 * <p>So the check lives on the records every template reads through, not in any one template.
 */
class ReportLinksAreWebOnlyTest {

	@Test
	@DisplayName("http and https survive, any other scheme becomes no link at all")
	void onlyWebSchemesSurvive() {
		assertThat(card("https://reuters.com/a").url()).isEqualTo("https://reuters.com/a");
		assertThat(card("http://example.org/b").url()).isEqualTo("http://example.org/b");
		assertThat(card("javascript:alert(document.cookie)").url()).isNull();
		assertThat(card("JAVASCRIPT:alert(1)").url()).isNull();
		assertThat(card("data:text/html,x").url()).isNull();
		assertThat(card("file:///etc/passwd").url()).isNull();
		assertThat(card(" https://padded.example ").url())
				.as("padding is trimmed, not treated as a foreign scheme")
				.isEqualTo("https://padded.example");
		assertThat(card(null).url()).isNull();
	}

	@Test
	@DisplayName("the brief's news items sit behind the same boundary")
	void newsItemsAreCoveredToo() {
		assertThat(new PortfolioBrief.NewsItem("h", "s", "javascript:x", null).url()).isNull();
		assertThat(new PortfolioBrief.NewsItem("h", "s", "https://ok.example", null).url())
				.isEqualTo("https://ok.example");
	}

	private static MarketReport.StoryCard card(String url) {
		return new MarketReport.StoryCard("headline", "summary", "source", url, null);
	}
}
