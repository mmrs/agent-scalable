package capital.scalable.agent.mcp;

import java.util.List;

import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.stereotype.Service;

/**
 * What the host must do before it can call {@code build_market_report}.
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

	@McpPrompt(name = "daily_market_brief",
			description = "How to research the daily market brief before calling "
					+ "build_market_report. Requires live web search; this server has no market "
					+ "data of its own.")
	public GetPromptResult dailyMarketBrief() {
		return new GetPromptResult(
				"Research for the daily market brief",
				List.of(new PromptMessage(Role.USER, new TextContent(TEXT))));
	}

	private static final String TEXT = """
			Produce the daily market brief. Everything except *which instruments to cover* is web \
			research — this server holds no market data, and `build_market_report` renders exactly \
			what you pass it.

			**Search the web for every figure. Do not answer from training knowledge.** A brief \
			built from memory looks identical to a correct one and is silently stale, which is the \
			one failure that cannot be spotted downstream. If a figure cannot be found, omit it \
			rather than estimating.

			Which instruments to cover: call `get_portfolio_status` for the holdings **and its \
			`watchlist`**, and `get_earnings_calendar` for who reports. Those two are the server's \
			own answers and are the only parts you should not research. Cover the watchlist as \
			well as the holdings — a watched name is one the user asked to be told about, and a \
			brief that quietly covers only what is held reads as complete.

			Gather, all same-day:

			1. Indices — S&P 500, Nasdaq Composite, Dow Jones, and the Philadelphia Semiconductor \
			Index. Level and day move for each.
			2. Core stocks — the mega-caps, with the same figures.
			3. What is moving markets — a few stories, each with the source you took it from.
			4. Watchlist news — anything on the held and watched instruments, each with its source.
			5. Sentiment — one paragraph on the day's tone.
			6. Upcoming earnings — mark `confirmed=false` where the date is not confirmed.

			If markets were closed, use the most recent close, set `marketsClosed`, and cover news \
			since that close. A stale close presented as today's is the same failure as answering \
			from memory.

			Then call `build_market_report` with what you found. Pass empty lists for sections you \
			could not research; the report renders without them and says so, which is honest. \
			Inventing a plausible figure to fill a section is not.
			""";
}
