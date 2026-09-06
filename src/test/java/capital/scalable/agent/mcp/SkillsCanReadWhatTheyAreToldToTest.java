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
 * from {@code portfolio_status}, which did not return one.
 *
 * <p>Nothing would have reported it: the skill activates on cutover day, the model finds no such
 * field, and the answer covers only the holdings — complete-looking, and quietly missing every
 * instrument the user asked to be told about.
 *
 * <p>The check is deliberately blunt. It reads the tool names and result fields the skill drafts
 * name in backticks and requires each to exist in the server, rather than trying to model what the
 * skill means. A blunt check that runs is worth more than a precise one that does not.
 */
class SkillsCanReadWhatTheyAreToldToTest {

	/**
	 * The one source of each playbook. {@code .claude/skills/<name>/SKILL.md} is a link to it,
	 * so reading here reads what every CLI reads.
	 *
	 * <p>This once read the {@code skill-drafts} directory inside the migration change, and would
	 * have stayed green guarding a frozen document after the drafts became live files. The lesson
	 * holds: read the file the model reads.
	 */
	private static final Path PLAYBOOKS = Path.of("playbooks");

	/**
	 * The skills that call the server — named rather than globbed, so a skill that names no tool of
	 * ours never reads as missing fields.
	 */
	private static final List<String> PORTFOLIO_SKILLS =
			List.of("instruct", "market-report", "portfolio", "portfolio-report", "research");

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

	@Test
	@DisplayName("asked to log out, the portfolio playbook prints the command and calls nothing")
	void logoutIsAnsweredWithTheCommand() throws IOException {
		// No tool ends the session, so the instruction has to point at the user's own terminal,
		// or the model improvises a route.
		String portfolio = Files.readString(PLAYBOOKS.resolve("portfolio.md"));

		assertThat(portfolio).contains("Never log out");
		assertThat(portfolio).contains("logout command");
		assertThat(portfolio).doesNotContain("broker_session_end");
	}

	private static List<Path> skills() {
		return PORTFOLIO_SKILLS.stream().map(name -> PLAYBOOKS.resolve(name + ".md")).toList();
	}

	@Test
	@DisplayName("every tool a staged skill calls is a tool the server advertises")
	void everyNamedToolExists() throws IOException {
		String declared = allSources(MCP);
		List<String> missing = new ArrayList<>();
		int examined = 0;

		for (Path skill : skills()) {
			Matcher named = Pattern.compile("`([a-z][a-z_-]{3,})`").matcher(Files.readString(skill));
			while (named.find()) {
				String candidate = named.group(1);
				if (!candidate.contains("_") || NOT_AN_API.contains(candidate)) {
					continue;   // a single word is prose; only snake_case names a tool or a field
				}
				examined++;
				// The quoted form only. A bare occurrence matches any identifier or comment word
				// in the mcp sources, which passed names the server does not actually advertise.
				if (!declared.contains("\"" + candidate + "\"")) {
					missing.add(skill.getFileName() + ": " + candidate);
				}
			}
		}

		assertThat(examined)
				.as("the sweep matched no snake_case name — the regex has stopped reaching the skills")
				.isGreaterThan(5);
		assertThat(missing)
				.as("a staged skill names something the server does not have:%n  %s",
						String.join("%n  ", missing))
				.isEmpty();
	}

	@Test
	@DisplayName("the watchlist two skills are told to read is actually returned")
	void portfolioStatusCarriesTheWatchlist() {
		// Named explicitly rather than left to the sweep above: `watchlist` is a plain word and
		// the sweep reads it as prose either way.
		//
		// Checked by reflection rather than by searching the source. A source check for
		// "List<WatchedInstrument> watchlist" still passes after the component is renamed to
		// `watchlistX`, since the old text is a prefix of the new one.
		//
		// A substring check on source manufactures reassurance; the record's own shape cannot be
		// satisfied by a coincidence.
		assertThat(PortfolioTools.PortfolioStatus.class.getRecordComponents())
				.as("portfolio_status must return a component named exactly 'watchlist'")
				.anySatisfy(component -> {
					assertThat(component.getName()).isEqualTo("watchlist");
					assertThat(component.getType()).isEqualTo(List.class);
				});
	}

	@Test
	@DisplayName("the skills are found at all, so a green run means something")
	void skillsExist() {
		// The whole file passes vacuously if a skill is renamed or moved. Named individually rather
		// than counted, so "one was renamed and another added" cannot balance out to five.
		assertThat(skills()).allSatisfy(skill ->
				assertThat(skill).as("a skill this test guards has moved").exists());
	}
}
