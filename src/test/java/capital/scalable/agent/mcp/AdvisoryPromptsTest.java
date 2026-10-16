package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The research instruction is served, and says the thing that matters.
 *
 * <p>The server advertises a prompts capability and defined none, so a host had no way to learn what
 * `report_market` needs before it is called.
 *
 * <p>The tool takes indices, stories and earnings as parameters — a host that has not been told to
 * search will pass whatever it remembers, and a brief built from training knowledge is
 * indistinguishable from a correct one.
 */
class AdvisoryPromptsTest extends BaseIT {

	@Autowired
	private AdvisoryPrompts prompts;

	@Test
	@DisplayName("the prompt insists on live search rather than recall")
	void insistsOnSearching() {
		String text = this.prompts.dailyMarketBrief().messages().get(0).content().toString();

		assertThat(text).contains("Do not answer from training knowledge");
		assertThat(text).contains("Search the web");
	}

	@Test
	@DisplayName("it names the two things the host must not research")
	void namesTheServersOwnAnswers() {
		// Researching the holdings instead of asking would produce a brief about instruments the
		// user does not own, which reads as correct.
		String text = this.prompts.dailyMarketBrief().messages().get(0).content().toString();

		assertThat(text).contains("portfolio_status").contains("earnings_calendar");
	}

	@Test
	@DisplayName("it asks the calendar for the days ahead and for news on every watched name")
	void coversTheWholeWatchlistAndTheWeekAhead() {
		// Called bare the calendar answers today alone; three scheduled briefs shipped with no
		// upcoming earnings and no watchlist news because nothing said otherwise.
		String text = this.prompts.dailyMarketBrief().messages().get(0).content().toString();

		assertThat(text).contains("ten days ahead").contains("Search every name");
	}

	@Test
	@DisplayName("it says to omit a section rather than invent one")
	void prefersOmissionToInvention() {
		String text = this.prompts.dailyMarketBrief().messages().get(0).content().toString();

		assertThat(text).contains("omit it rather than estimating");
		assertThat(text).contains("Pass empty lists");
	}

	@Test
	@DisplayName("it covers every parameter the tool takes")
	void coversTheToolsParameters() {
		// A prompt that asked for less than the tool accepts would quietly produce thinner briefs
		// than the previous system's, which is the shape of loss this migration has to avoid.
		String text = this.prompts.dailyMarketBrief().messages().get(0).content().toString();

		assertThat(text).contains("Indices").contains("Core stocks").contains("moving markets")
				.contains("Watchlist news").contains("Sentiment").contains("earnings")
				.contains("marketsClosed");
	}
}
