package capital.scalable.agent.mcp.config;

import java.util.List;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.Prompt;
import io.modelcontextprotocol.spec.McpSchema.PromptMessage;
import io.modelcontextprotocol.spec.McpSchema.Role;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

import capital.scalable.agent.chat.service.PlaybookService;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Every playbook, served as an MCP prompt as well — the {@code daily_market_brief} precedent
 * extended to the set.
 *
 * <p>Registered from the files rather than declared one method per playbook, so adding a
 * playbook is adding a file. The prompt route reaches Claude Code; {@code playbook_get} is the
 * one that reaches a client that never lists prompts.
 *
 * <p>The listing is fixed at startup — a new playbook needs a restart to be advertised — but the
 * text is read when the prompt is asked for, not closed over here. Snapshotting it left this
 * route serving yesterday's copy while {@code playbook_get} and both skill trees served the file.
 */
@Configuration(proxyBeanMethods = false)
public class PlaybookPromptsConfiguration {

	@Bean
	List<McpServerFeatures.SyncPromptSpecification> playbookPrompts(PlaybookService playbooks) {
		return playbooks.all().stream()
				.map(playbook -> new McpServerFeatures.SyncPromptSpecification(
						Prompt.builder(playbook.name()).description(playbook.description())
								.arguments(List.of()).build(),
						(exchange, request) -> GetPromptResult
								.builder(List.of(new PromptMessage(Role.USER, TextContent.builder(
										playbooks.get(playbook.name())
												.map(PlaybookService.Playbook::text)
												.orElseGet(playbook::text)).build())))
								.description(playbook.description()).build()))
				.toList();
	}
}
