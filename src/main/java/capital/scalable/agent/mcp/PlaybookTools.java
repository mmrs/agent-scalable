package capital.scalable.agent.mcp;

import java.util.List;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.chat.service.PlaybookService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;

/**
 * The playbooks, reachable as tools.
 *
 * <p>Claude Code loads them natively as skills, and MCP prompts serve them too — but a CLI whose
 * model never calls {@code prompts/list} ({@code agy} does not) has only tools. Every MCP client
 * hands its model the tools, so this is the route that reaches every backend.
 *
 * <p>Read-only, and in chat scope by design: an answer that cannot read its own playbook is
 * worse than one that spends a call to fetch it.
 */
@RequiredArgsConstructor
@Service
public class PlaybookTools {

	private final PlaybookService playbooks;

	/** A playbook as listed: enough to choose by, without the text. */
	public record PlaybookSummary(String name, String description) {
	}

	@McpTool(name = "playbook_list",
			description = "The playbooks this agent follows — one per kind of question: "
					+ "portfolio, research, instruct, portfolio-report, market-report — each with "
					+ "the questions it covers. Choose one, then fetch it with playbook_get and "
					+ "follow it. The research contract for the market brief is also fetchable, "
					+ "as daily_market_brief.")
	public List<PlaybookSummary> listPlaybooks() {
		return this.playbooks.all().stream()
				.map(playbook -> new PlaybookSummary(playbook.name(), playbook.description()))
				.toList();
	}

	/** The playbook's full text, or a refusal that names what exists. */
	public record PlaybookText(String name, boolean found, String text) {
	}

	@McpTool(name = "playbook_get",
			description = "The full text of one playbook, to follow for the current question. "
					+ "Names come from playbook_list; daily_market_brief is the market brief's "
					+ "research contract. Not found is stated, never substituted.")
	public PlaybookText getPlaybook(
			@McpToolParam(description = "A name from playbook_list, or daily_market_brief",
					required = true) String name) {
		if (AdvisoryPrompts.DAILY_MARKET_BRIEF.equals(name)) {
			return new PlaybookText(name, true, AdvisoryPrompts.dailyMarketBriefText());
		}
		// One read of the directory, used for both the lookup and the names in the failure —
		// otherwise a wrong name costs two listings and ten file reads.
		List<PlaybookService.Playbook> all = this.playbooks.all();
		return all.stream().filter(playbook -> playbook.name().equals(name)).findFirst()
				.map(playbook -> new PlaybookText(name, true, playbook.text()))
				.orElseGet(() -> new PlaybookText(name, false, "No playbook named \"" + name
						+ "\". Those that exist: "
						+ all.stream().map(PlaybookService.Playbook::name).toList()
						+ ", and daily_market_brief."));
	}
}
