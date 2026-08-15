package capital.scalable.agent.platform;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The only platform-specific material in the application. It is declarative on purpose: a
 * supervisor that schedules anything would be a second implementation of the monitor.
 */
class SupervisorDescriptorTest {

	private static final SupervisorDescriptor.Definition DEFINITION =
			new SupervisorDescriptor.Definition("capital.scalable.agent",
					"/opt/homebrew/bin/java", "/srv/agent/agent-server.jar", "/srv/agent",
					List.of("/opt/homebrew/bin", "/usr/bin", "/bin"));

	private final SupervisorDescriptor descriptor = new SupervisorDescriptor();

	@ParameterizedTest
	@EnumSource(Platform.class)
	@DisplayName("every platform produces a descriptor, including the unknown one")
	void everyPlatformRenders(Platform platform) {
		assertThat(this.descriptor.render(platform, DEFINITION)).isNotBlank();
	}

	@ParameterizedTest
	@EnumSource(value = Platform.class, names = { "MACOS", "LINUX" })
	@DisplayName("every real descriptor sets an explicit absolute PATH")
	void pathIsAlwaysExplicit(Platform platform) {
		// The Python system's hard-won lesson: a supervisor never sees a login shell's PATH, so
		// one that inherits it works by hand and fails at boot.
		String rendered = this.descriptor.render(platform, DEFINITION);

		assertThat(rendered).contains("/opt/homebrew/bin");
		assertThat(rendered).contains("PATH");
	}

	@ParameterizedTest
	@EnumSource(value = Platform.class, names = { "MACOS", "LINUX" })
	@DisplayName("every real descriptor restarts the process")
	void restartsOnFailure(Platform platform) {
		String rendered = this.descriptor.render(platform, DEFINITION).toLowerCase();

		assertThat(rendered).satisfiesAnyOf(
				text -> assertThat(text).contains("keepalive"),
				text -> assertThat(text).contains("restart"));
	}

	@ParameterizedTest
	@EnumSource(value = Platform.class, names = { "MACOS", "LINUX" })
	@DisplayName("no descriptor schedules anything — the application owns all timing")
	void noSchedulingInDescriptors(Platform platform) {
		// A cron expression or timer here would be a second, divergent copy of the monitor's
		// schedule, which is exactly what replacing services.py was meant to avoid.
		String rendered = this.descriptor.render(platform, DEFINITION).toLowerCase();

		assertThat(rendered).doesNotContain("startcalendarinterval");
		assertThat(rendered).doesNotContain("startinterval");
		assertThat(rendered).doesNotContain("oncalendar");
		assertThat(rendered).doesNotContain("crontab");
	}

	@Test
	@DisplayName("macOS produces a LaunchAgent, never a LaunchDaemon")
	void macosIsAnAgent() {
		// A daemon runs outside the user session and cannot unlock the login keychain, where the
		// broker credential lives — the precondition verified in task 1.1.
		String rendered = this.descriptor.render(Platform.MACOS, DEFINITION);

		assertThat(rendered).contains("<plist").contains("RunAtLoad");
		assertThat(rendered.toLowerCase()).doesNotContain("launchdaemon");
	}

	@Test
	@DisplayName("an unknown platform explains how to start it by hand")
	void unknownIsHonest() {
		assertThat(this.descriptor.render(Platform.UNKNOWN, DEFINITION))
				.contains("-jar").contains("Start it yourself");
	}

	@ParameterizedTest
	@ValueSource(strings = { "Mac OS X", "Darwin", "Linux", "Windows 11", "SunOS" })
	@DisplayName("platform detection covers the names actually reported")
	void detectionWorks(String osName) {
		assertThat(Platform.of(osName)).isNotNull();
	}

	@Test
	@DisplayName("detection maps each family correctly")
	void detectionIsCorrect() {
		assertThat(Platform.of("Mac OS X")).isEqualTo(Platform.MACOS);
		assertThat(Platform.of("Linux")).isEqualTo(Platform.LINUX);
		assertThat(Platform.of("SunOS")).isEqualTo(Platform.UNKNOWN);
	}

	@Test
	@DisplayName("an unsupported host degrades to UNKNOWN rather than to a broken supervisor")
	void windowsIsUnknown() {
		// The server runs on macOS and Linux only. Windows used to be its own constant with a
		// service renderer; it is UNKNOWN now, which is the honest answer — the descriptor tells
		// the reader how to start it by hand instead of writing a file nobody installs.
		assertThat(Platform.of("Windows 11")).isEqualTo(Platform.UNKNOWN);
		assertThat(this.descriptor.render(Platform.of("Windows 11"), DEFINITION))
				.contains("Start it yourself");
	}

	@Test
	@DisplayName("a descriptor for another platform can be produced from this one")
	void crossPlatformGeneration() {
		// Generating a systemd unit on a Mac is the point of separating detection from rendering.
		assertThat(this.descriptor.render(Platform.LINUX, DEFINITION)).contains("[Service]");
		assertThat(this.descriptor.render(Platform.MACOS, DEFINITION)).contains("<plist");
	}
}
