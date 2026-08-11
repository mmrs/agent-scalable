package capital.scalable.agent.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A skill that reads a field must be reading a field that exists.
 *
 * <p>Written after finding that two staged skills instruct the model to take the {@code watchlist}
 * from {@code get_portfolio_status}, which did not return one. Nothing would have reported it: the
 * skill activates on cutover day, the model would find no such field, and the answer that came back
 * would cover only the holdings — complete-looking, and quietly missing every instrument the user
 * asked to be told about.
 *
 * <p>The check is deliberately blunt. It reads the tool names and result fields the skill drafts
 * name in backticks and requires each to exist in the server, rather than trying to model what the
 * skill means. A blunt check that runs is worth more than a precise one that does not.
 */
class SkillsCanReadWhatTheyAreToldToTest {

	private static final Path DRAFTS =
			Path.of("openspec", "changes", "migrate-to-spring-boot-mcp-server", "skill-drafts");

	private static final Path MCP = Path.of("src/main/java/capital/scalable/agent/mcp");

	/** Backticked identifiers that are prose rather than an API: skill names, config sections. */
	private static final Set<String> NOT_AN_API = Set.of(
			"portfolio", "research", "instruct", "portfolio-report", "market-report");

	private static String allSources(Path directory) throws IOException {
		try (Stream<Path> files = Files.walk(directory)) {
			StringBuilder all = new StringBuilder();
			for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
				all.append(Files.readString(file));
			}
			return all.toString();
		}
	}

	private static List<Path> drafts() throws IOException {
		try (Stream<Path> files = Files.walk(DRAFTS)) {
			return files.filter(p -> p.getFileName().toString().equals("SKILL.md")).sorted().toList();
		}
	}

	@Test
	@DisplayName("every tool a staged skill calls is a tool the server advertises")
	void everyNamedToolExists() throws IOException {
		String declared = allSources(MCP);
		List<String> missing = new ArrayList<>();

		for (Path draft : drafts()) {
			Matcher named = Pattern.compile("`([a-z][a-z_]{3,})`").matcher(Files.readString(draft));
			while (named.find()) {
				String candidate = named.group(1);
				if (!candidate.contains("_") || NOT_AN_API.contains(candidate)) {
					continue;   // a single word is prose; only snake_case names a tool or a field
				}
				if (!declared.contains("\"" + candidate + "\"") && !declared.contains(candidate)) {
					missing.add(draft.getParent().getFileName() + ": " + candidate);
				}
			}
		}

		assertThat(missing)
				.as("a staged skill names something the server does not have:%n  %s",
						String.join("%n  ", missing))
				.isEmpty();
	}

	@Test
	@DisplayName("the watchlist two skills are told to read is actually returned")
	void portfolioStatusCarriesTheWatchlist() {
		// Named explicitly rather than left to the sweep above, because this is the one that was
		// wrong: `watchlist` is a plain word and the sweep reads it as prose either way.
		//
		// Checked by reflection rather than by searching the source. The first version of this
		// asserted the source contained "List<WatchedInstrument> watchlist" — which still passes
		// after renaming the component to `watchlistX`, because the old text is a prefix of the
		// new one. A substring check on source manufactures reassurance; the record's own shape
		// cannot be satisfied by a coincidence.
		assertThat(PortfolioTools.PortfolioStatus.class.getRecordComponents())
				.as("get_portfolio_status must return a component named exactly 'watchlist'")
				.anySatisfy(component -> {
					assertThat(component.getName()).isEqualTo("watchlist");
					assertThat(component.getType()).isEqualTo(List.class);
				});
	}

	@Test
	@DisplayName("the drafts are found at all, so a green run means something")
	void draftsExist() throws IOException {
		// The whole file passes vacuously if the directory moves or is retired early.
		assertThat(drafts()).hasSizeGreaterThanOrEqualTo(5);
	}
}
