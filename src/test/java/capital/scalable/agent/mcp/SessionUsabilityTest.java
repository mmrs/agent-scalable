package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionTerminatorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A healthy session must not read as a broken one.
 *
 * <p>On 22.08.2026 the chat refused to rebuild a report and told the user to re-authenticate,
 * while five broker reads were succeeding either side of it. It had asked for the session status,
 * seen mode UNKNOWN with an empty subject and readOnlyProven=false, and read that as an outage.
 *
 * <p>It is not one. This CLI never reports scope, so UNKNOWN is the ordinary answer on every call.
 * The payload now says outright whether the account can be read, rather than leaving a caller to
 * infer it from a mode that means something else.
 */
@DisplayName("the session status says whether it works, not only what it permits")
class SessionUsabilityTest {

	private static SessionTools toolsReporting(SessionMode mode) {
		SessionModeDetectorService modes = mock(SessionModeDetectorService.class);
		when(modes.detect(any())).thenReturn(
				new SessionModeDetectorService.Status(mode, "", "detail"));
		return new SessionTools(mock(ScClient.class), modes, mock(SessionTerminatorService.class));
	}

	@Test
	@DisplayName("UNKNOWN with an empty subject is usable — the state this CLI always reports")
	void unknownIsUsable() {
		SessionTools.SessionStatus status = toolsReporting(SessionMode.UNKNOWN).getSessionStatus();

		assertThat(status.usable())
				.as("the exact payload the chat mistook for an outage")
				.isTrue();
		assertThat(status.mode()).isEqualTo("UNKNOWN");
		assertThat(status.subject()).isEmpty();
		assertThat(status.readOnlyProven())
				.as("read-only is never assumed, and that is not a fault either")
				.isFalse();
	}

	@ParameterizedTest(name = "{0} is usable")
	@DisplayName("every session that can reach the account reports usable")
	@EnumSource(value = SessionMode.class, names = { "READ_ONLY", "READ_WRITE", "UNKNOWN" })
	void reachableSessionsAreUsable(SessionMode mode) {
		assertThat(toolsReporting(mode).getSessionStatus().usable()).isTrue();
	}

	@ParameterizedTest(name = "{0} is not usable")
	@DisplayName("only a session that cannot reach the account reports unusable")
	@EnumSource(value = SessionMode.class,
			names = { "NOT_LOGGED_IN", "NOT_INSTALLED", "NOT_ALLOWLISTED" })
	void unreachableSessionsAreNotUsable(SessionMode mode) {
		assertThat(toolsReporting(mode).getSessionStatus().usable()).isFalse();
	}

	@Test
	@DisplayName("read-only proven and usable are different claims")
	void provenIsNotTheSameAsWorking() {
		SessionTools.SessionStatus readOnly =
				toolsReporting(SessionMode.READ_ONLY).getSessionStatus();
		SessionTools.SessionStatus readWrite =
				toolsReporting(SessionMode.READ_WRITE).getSessionStatus();

		assertThat(readOnly.readOnlyProven()).isTrue();
		assertThat(readWrite.readOnlyProven())
				.as("a writable session is a state to correct, not a broken one")
				.isFalse();
		assertThat(readWrite.usable()).isTrue();
	}

	@Test
	@DisplayName("the tool's own description tells a caller which field decides")
	void theDescriptionNamesTheDecidingField() throws NoSuchMethodException {
		String description = SessionTools.class.getMethod("getSessionStatus")
				.getAnnotation(org.springframework.ai.mcp.annotation.McpTool.class).description();

		// The chat reads this before it reads the payload; leaving the rule out of it is how a
		// caller ends up inferring an outage from a mode that never meant one.
		assertThat(description)
				.contains("usable")
				.contains("UNKNOWN");
	}
}
