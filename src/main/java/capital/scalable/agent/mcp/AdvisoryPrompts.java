package capital.scalable.agent.mcp;

import java.util.List;

import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.stereotype.Service;

/**
 * What the host must do before it can call {@code report_market}.
 *
 * <p>D9 splits the market brief: research belongs to the host, rendering to this server. That leaves a
 * gap nothing else fills — the server cannot search the web, and the tool takes indices, stories and
 * earnings as parameters, so a host that has not been told what to gather supplies what it remembers.
 *
 * <p>Training knowledge dressed as a market brief is worse than no brief: the numbers look current and
 * are not, and nothing downstream can tell the difference.
 *
 * <p>Served as an MCP prompt rather than written into the tool description because the instruction
 * is about work done <em>before</em> the call, and a description is read when deciding whether to
 * make one.
 */
@Service
public class AdvisoryPrompts {

	/** The prompt's name — also the name {@code playbook_get} answers to with the same text. */
	public static final String DAILY_MARKET_BRIEF = "daily_market_brief";

	/** The same contract, for the tool route: a client that never lists prompts still gets it. */
	static String dailyMarketBriefText() {
		return TEXT;
	}

	@McpPrompt(name = DAILY_MARKET_BRIEF,
			description = "How to research the daily market brief before calling "
					+ "report_market. Requires live web search; this server has no market "
					+ "data of its own.")
	public GetPromptResult dailyMarketBrief() {
		return GetPromptResult
				.builder(List.of(new PromptMessage(Role.USER, TextContent.builder(TEXT).build())))
				.description("Research for the daily market brief")
				.build();
	}

	private static final String TEXT = """
			Produce the daily market brief. Everything except *which instruments to cover* is web \
			research — this server holds no market data, and `report_market` renders exactly \
			what you pass it.

			**Search the web for every figure. Do not answer from training knowledge.** A brief \
			built from memory looks identical to a correct one and is silently stale, which is the \
			one failure that cannot be spotted downstream. If a figure cannot be found, omit it \
			rather than estimating.

			Which instruments to cover: call `portfolio_status` for the holdings **and its \
			`watchlist`** — the server's own answer, and the one part you should not research. \
			Upcoming earnings are not yours either: the server adds them from its stored calendar, \
			so do not call `earnings_calendar` for this brief. Cover the watchlist as \
			well as the holdings — a watched name is one the user asked to be told about, and a \
			brief that quietly covers only what is held reads as complete.

			Gather, all same-day:

			1. Indices — S&P 500, Nasdaq Composite, Dow Jones, and the Philadelphia Semiconductor \
			Index. Level and day move for each.
			2. Core stocks — the mega-caps, with the same figures.
			3. What is moving markets — a few stories, each with the source you took it from.
			4. Watchlist news — anything material on the held and watched instruments, each with its \
			source and with the company's name first in the headline. Search every name, a few per query, not a sample; a name already in section 3 is \
			the only one to skip.
			Mark each story and news item `sentiment` POSITIVE, NEGATIVE or NEUTRAL: what it means for \
			the company, or for stocks as a whole in section 3. Judge the news, not the article's tone \
			or the day's price move; mixed or unclear is NEUTRAL.
			5. Sentiment — one paragraph on the day's tone.

			Decide whether the US session is open from the time you are given, never by assuming. \
			The regular session is 09:30–16:00 New York time on weekdays. Inside it, use intraday \
			levels and moves and say the time they are as of. Outside it, use the most recent close, \
			set `asOfNote` to a sentence naming that close (its date and time), and cover news since \
			that close. Never set `asOfNote` during \
			the session. A stale close presented as today's is the same failure as answering from \
			memory.

			Then call `report_market` with what you found. Pass empty lists for sections you \
			could not research; the report renders without them and says so, which is honest. \
			Inventing a plausible figure to fill a section is not.
			""";
}
