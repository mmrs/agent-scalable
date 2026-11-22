package capital.scalable.agent.console;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the Jobs and Health pages show the server's own state, behind the sign-in")
class ConsoleSystemPagesTest extends ConsoleIT {

	@BeforeEach
	void signInFirst() throws Exception {
		signIn();
	}

	@Test
	@DisplayName("Jobs lists the scheduled jobs with their next run")
	void jobs() throws Exception {
		String page = get(CONSOLE_PORT, "/console/jobs", false).body();

		assertThat(page).contains("scheduled jobs", "Next run", "⚙️ Settings sync", "id=\"live\"",
				"data-seconds=\"1\"", "data-key=\"⚙️ Settings sync\"");
	}

	@Test
	@DisplayName("Health shows the database answering, memory, the settings sync and the jobs")
	void health() throws Exception {
		String page = get(CONSOLE_PORT, "/console/health", false).body();

		assertThat(page).contains("System health", "answering", "Heap", "Last sync", "Last run failed", "CPU, whole machine",
				"id=\"live\"", "data-seconds=\"1\"");
	}

	@Test
	@DisplayName("both are behind the sign-in")
	void needSignIn() throws Exception {
		this.browser = Browser.fresh();
		assertThat(get(CONSOLE_PORT, "/console/jobs", false).statusCode()).isEqualTo(302);
		assertThat(get(CONSOLE_PORT, "/console/health", false).statusCode()).isEqualTo(302);
	}
}
