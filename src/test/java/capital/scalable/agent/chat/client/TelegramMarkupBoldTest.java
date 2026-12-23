package capital.scalable.agent.chat.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Bold where it was meant, and never inside a name that carries its own underscores. */
class TelegramMarkupBoldTest {

	@Test
	@DisplayName("a tool's name keeps its underscores")
	void namesKeepTheirUnderscores() {
		assertThat(TelegramMarkup.toHtml("Ask mcp__scalable__find now"))
				.isEqualTo("Ask mcp__scalable__find now");
	}

	@Test
	@DisplayName("both spellings of bold still work, one of them against a word")
	void boldStillWorks() {
		assertThat(TelegramMarkup.toHtml("__SELL__ and **BUY**s"))
				.isEqualTo("<b>SELL</b> and <b>BUY</b>s");
	}

	@Test
	@DisplayName("a link's address keeps its underscores and stars, and its label its emphasis")
	void addressesAreNotEmphasised() {
		assertThat(TelegramMarkup.toHtml("See [**the** note](https://example.com/_news_/a*b*c) and `x_y`"))
				.isEqualTo("See <a href=\"https://example.com/_news_/a*b*c\"><b>the</b> note</a> and <code>x_y</code>");
	}
}
