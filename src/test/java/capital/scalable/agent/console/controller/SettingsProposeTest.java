package capital.scalable.agent.console.controller;

import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.ProjectionProperties;
import capital.scalable.agent.config.repository.SettingAuditRepository;
import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.console.service.ChatProviderRequestService;
import capital.scalable.agent.console.service.RestartRequestService;
import capital.scalable.agent.console.service.SettingChangeService;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

/** The settings form as a browser posts it, through Spring's own parameter binding. */
class SettingsProposeTest {

	private static final String KEY = "agent.projection.excluded-descriptions";

	@Test
	@DisplayName("a lone list entry with a comma is refused, not quietly split into two")
	void loneEntryWithACommaIsRefused() throws Exception {
		SettingsService settings = mock(SettingsService.class);
		when(settings.typeOf(KEY)).thenReturn(Optional.of(ProjectionProperties.class
				.getDeclaredMethod("excludedDescriptions").getGenericReturnType()));
		SettingChangeService changes = mock(SettingChangeService.class);
		ChatProperties chat = mock(ChatProperties.class);
		when(chat.providers()).thenReturn(Map.of());
		SettingsController controller = new SettingsController(settings, changes, mock(RestartRequestService.class),
				mock(ChatProviderRequestService.class), mock(SettingAuditRepository.class), ZoneOffset.UTC, chat);

		MockMvcBuilders.standaloneSetup(controller).build()
				.perform(post("/console/settings/propose").principal(new TestingAuthenticationToken("owner", ""))
						.param("key", KEY).param("value", "Dividend, * (Transfer *)"))
				.andExpect(content().string(containsString("cannot contain a comma")));

		verifyNoInteractions(changes);
	}
}
