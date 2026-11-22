package capital.scalable.agent.platform.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceRestartServiceTest {

	private static final String PROD = "0::/user.slice/user-1000.slice/user@1000.service/app.slice/agent-scalable.service\n";

	@TempDir
	Path dir;

	private ServiceRestartService running(String cgroup) throws IOException {
		Path file = this.dir.resolve("cgroup");
		Files.writeString(file, cgroup);
		return new ServiceRestartService("agent-scalable", file);
	}

	@Test
	@DisplayName("the agent's own user unit is found")
	void findsItsUnit() throws IOException {
		assertThat(running(PROD).unit()).contains("agent-scalable.service");
	}

	@Test
	@DisplayName("a run from a terminal has nothing to restart")
	void terminalHasNone() throws IOException {
		assertThat(running("0::/user.slice/user-1000.slice/user@1000.service/app.slice/"
				+ "app-gnome-terminal-1234.scope\n").unit()).isEmpty();
	}

	@Test
	@DisplayName("another unit is never restarted, even one the agent runs inside")
	void otherUnitRefused() throws IOException {
		ServiceRestartService inside = running(
				"0::/user.slice/user-1000.slice/user@1000.service/app.slice/claude-remote.service\n");

		assertThat(inside.unit()).isEmpty();
		assertThat(inside.restart()).isFalse();
	}

	@Test
	@DisplayName("a system unit is not a user unit, and the user manager is not a service to restart")
	void onlyUnderTheUserManager() {
		assertThat(ServiceRestartService.unitOf("0::/system.slice/agent-scalable.service\n")).isEmpty();
		assertThat(ServiceRestartService.unitOf("0::/user.slice/user-1000.slice/user@1000.service\n")).isEmpty();
	}

	@Test
	@DisplayName("no cgroup file reads as nothing to restart")
	void missingFile() {
		assertThat(new ServiceRestartService("agent-scalable", this.dir.resolve("absent")).unit()).isEmpty();
	}
}
