package capital.scalable.agent.safety;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 9.7 and design D0's one hard limit: idiomatic redesign may change any shape, but it may not
 * drop a feature.
 *
 * <p>The spec enumerates the capabilities the previous system had. This maps them to what the
 * server advertises and fails when one is unaccounted for.
 *
 * <p>Crucially it fails with the missing names printed, so an incomplete surface is a list to work
 * through rather than a number to argue about — and so "we forgot the earnings check" cannot be
 * discovered after cutover.
 */
class FeatureSurfaceTest extends MonitorFixturesIT {

	/**
	 * Every capability the terminal interface offers, mapped to the tool that must provide it.
	 * Taken from the {@code mcp-server} spec, which took it from the nine subcommands.
	 */
	private static final Map<String, String> REQUIRED = new LinkedHashMap<>(Map.of(
			"status — holdings with a verdict each", "portfolio_status",
			"why — the arithmetic behind one verdict", "portfolio_explain_verdict",
			"report portfolio — the brief", "report_portfolio",
			"report list — every report written", "report_list",
			"monitor — one intraday cycle", "monitor_run_cycle",
			"stats — per-day call tally", "usage_today",
			"report pnl — realized profit and loss", "report_pnl",
			"earnings — who reports today", "earnings_calendar",
			"report market — the daily market brief", "report_market"));

	/**
	 * A capability this server does not advertise, and why.
	 *
	 * @param deliberate true when the absence is a decision rather than unfinished work — the
	 *     distinction 9.7 turns on, since a documented removal and a missing feature look identical
	 *     from outside and only one of them is acceptable
	 */
	private record Absence(String why, boolean deliberate) {
	}

	/** Everything the previous system offers that this one does not expose as a tool. */
	private static final Map<String, Absence> NOT_ADVERTISED = new LinkedHashMap<>(Map.of(
			"chat — one foreground answer",
			new Absence("Deliberate. Chat is a CLI the bridge runs headless, reaching this server "
					+ "through the MCP tools above. Each provider brings its own perimeter — "
					+ "CLAUDE.md, the deny list and the block-trading hook for the one that runs "
					+ "in this repository; a private root, an allow-list and the hook's port for "
					+ "the one that does not. Re-implementing chat here would mean "
					+ "re-implementing both in Java.",
					true),
			"logout — end the broker session",
			new Absence("Deliberate. Ending the session is the user's own terminal command, as "
					+ "signing in is. A tool that only the operator may use would need the server "
					+ "to tell callers apart; a tool nobody may use over MCP needs nothing, so "
					+ "there is none rather than a scoped one. CommandGuard still refuses the CLI "
					+ "verb.",
					true)));

	@Autowired
	private ApplicationContext context;

	private List<String> advertised() {
		List<String> names = new ArrayList<>();
		for (String bean : this.context.getBeanDefinitionNames()) {
			Class<?> type = this.context.getType(bean);
			if (type == null) {
				continue;
			}
			for (Method method : type.getMethods()) {
				McpTool tool = method.getAnnotation(McpTool.class);
				if (tool != null) {
					names.add(tool.name().isBlank() ? method.getName() : tool.name());
				}
			}
		}
		return names;
	}

	@Test
	@DisplayName("every capability claimed as delivered is actually advertised")
	void claimedCapabilitiesExist() {
		List<String> advertised = advertised();
		List<String> missing = REQUIRED.entrySet().stream()
				.filter(entry -> !advertised.contains(entry.getValue()))
				.map(entry -> entry.getKey() + " → " + entry.getValue())
				.toList();

		assertThat(missing)
				.as("capabilities claimed but not advertised:%n  %s", String.join("%n  ", missing))
				.isEmpty();
	}

	@Test
	@DisplayName("every absence is accounted for, and says whether it was chosen")
	void absencesAreAccountedFor() {
		// Deliberately not an assertion that the list is empty. It is a checklist with reasons, so
		// an unfinished surface stays visible instead of being rounded up to "done" — and a
		// decided removal stays distinguishable from one, which is the whole point of 9.7.
		System.out.println("[surface] advertised: " + advertised());
		NOT_ADVERTISED.forEach((capability, absence) -> System.out.println(
				"[surface] absent (" + (absence.deliberate() ? "by decision" : "not built yet")
						+ "): " + capability + " — " + absence.why()));

		assertThat(NOT_ADVERTISED).allSatisfy((capability, absence) -> {
			assertThat(absence.why()).as("%s must say why it is absent", capability).isNotBlank();
			if (absence.deliberate()) {
				// A documented removal carries its reasoning, not a pointer to where the
				// reasoning was had. A change-plan number dates the decision and explains
				// nothing; what a reader needs is the why, which the label alone withholds.
				assertThat(absence.why())
						.as("%s is a documented removal, so it must say why, not merely that it "
								+ "was one", capability)
						.matches("(?is)^deliberate\\.\\s+\\S.*")
						.hasSizeGreaterThan(120);
			}
		});
	}

	@Test
	@DisplayName("nothing is missing by accident")
	void noAbsenceIsUnexplained() {
		// The closing condition for 9.7: not "the list is empty" but "nothing is absent without a
		// decision behind it". An entry flipping to deliberate=false is how unfinished work
		// re-announces itself here.
		List<String> unexplained = NOT_ADVERTISED.entrySet().stream()
				.filter(entry -> !entry.getValue().deliberate())
				.map(Map.Entry::getKey)
				.toList();

		assertThat(unexplained)
				.as("absent and still unbuilt:%n  %s", String.join("%n  ", unexplained))
				.isEmpty();
	}

	@Test
	@DisplayName("nothing outstanding is silently already advertised")
	void outstandingIsNotStale() {
		// If a capability gets built, its entry must move rather than linger and understate the
		// surface — the mirror of the missing-feature check.
		List<String> advertised = advertised();

		assertThat(NOT_ADVERTISED.keySet()).allSatisfy(capability -> {
			String hint = capability.split(" — ")[0].strip().replace(' ', '_');
			assertThat(advertised).noneMatch(name -> name.contains(hint));
		});
	}

	@Test
	@DisplayName("the surface is counted, delivered against decided-absent")
	void progressIsMeasurable() {
		int delivered = REQUIRED.size();
		long chosen = NOT_ADVERTISED.values().stream().filter(Absence::deliberate).count();
		long pending = NOT_ADVERTISED.size() - chosen;

		// Printed rather than asserted as a target: a count written into prose goes stale in
		// silence, and this one is read off the live maps every run.
		System.out.printf("[surface] %d delivered, %d absent by decision, %d still to build%n",
				delivered, chosen, pending);
		assertThat(delivered).isGreaterThan(NOT_ADVERTISED.size());
	}
}
