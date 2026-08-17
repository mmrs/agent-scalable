package capital.scalable.agent.schedule;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.schedule.service.StartupNoticeService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only a production start announces itself.
 *
 * <p>Checked by starting a context rather than by reading the annotation: {@code @Profile} on the
 * wrong bean of the pair, or a listener registered outside the profile, both leave the annotation
 * present and the message sending.
 *
 * <p>The suite boots this application dozens of times per run, and every one of those would reach
 * the real chat.
 */
@DisplayName("the start-up notice outside prod")
class StartupNoticeIsProdOnlyTest extends BaseIT {

	@Autowired
	private ApplicationContext context;

	@Test
	@DisplayName("is not registered at all")
	void notRegisteredOutsideProd() {
		assertThat(this.context.getBeansOfType(StartupNoticeService.class))
				.as("a non-prod profile must not announce its start to the chat")
				.isEmpty();
	}
}
