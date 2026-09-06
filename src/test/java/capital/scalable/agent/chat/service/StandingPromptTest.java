package capital.scalable.agent.chat.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The prompt every chat answer runs under, in both its openings.
 *
 * <p>Written because nothing called {@code forPlaybooks} at all: the seam it depends on was
 * located per call with an unguarded {@code substring}, so rewording one prose sentence would
 * have turned every agy answer into "Something went wrong" with a green build behind it.
 */
class StandingPromptTest {

	@Test
	@DisplayName("both openings carry the same body, and the seam still exists")
	void bothOpeningsShareTheBody() {
		String skills = StandingPrompt.forSkills(false);
		String playbooks = StandingPrompt.forPlaybooks(false);

		assertThat(skills).contains("Reports are a separate route.");
		assertThat(playbooks).contains("Reports are a separate route.");
		// Identical from the seam on, by construction rather than by two copies staying in step.
		int seam = skills.indexOf("Reports are a separate route.");
		assertThat(playbooks.substring(playbooks.indexOf("Reports are a separate route.")))
				.isEqualTo(skills.substring(seam));
	}

	@Test
	@DisplayName("each opening routes the way its CLI reaches the playbooks")
	void openingsDifferByMechanism() {
		assertThat(StandingPrompt.forPlaybooks(false))
				.contains("playbook_list").contains("playbook_get");
		assertThat(StandingPrompt.forSkills(false)).doesNotContain("playbook_list");
	}

	@Test
	@DisplayName("redaction is appended to both, never to one")
	void redactionAppliesToBoth() {
		assertThat(StandingPrompt.forSkills(true)).isNotEqualTo(StandingPrompt.forSkills(false));
		assertThat(StandingPrompt.forPlaybooks(true))
				.isNotEqualTo(StandingPrompt.forPlaybooks(false));
	}
}
