package capital.scalable.agent.platform;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which host the agent thinks it is on.
 *
 * <p>Lives here rather than beside the descriptor because {@code Platform.of} is package-private:
 * detection is deliberately not part of the API, and only the enum's own package may test it.
 */
class PlatformTest {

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
		// The server runs on macOS and Linux only, so Windows is UNKNOWN rather than a constant
		// of its own with a service renderer. That is the honest answer — the descriptor tells the
		// reader how to start it by hand instead of writing a file nobody installs.
		assertThat(Platform.of("Windows 11")).isEqualTo(Platform.UNKNOWN);
	}
}
