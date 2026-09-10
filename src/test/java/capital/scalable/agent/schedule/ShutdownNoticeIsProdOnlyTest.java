package capital.scalable.agent.schedule;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.schedule.service.ShutdownNoticeService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only a production stop announces itself.
 *
 * <p>The same guard as its start-up twin, and it matters more here: every context the suite closes
 * fires {@code ContextClosedEvent}, so a listener outside prod would send on every test class.
 */
@DisplayName("the shutdown notice outside prod")
class ShutdownNoticeIsProdOnlyTest extends BaseIT {

	@Autowired
	private ApplicationContext context;

	@Test
	@DisplayName("is not registered at all")
	void notRegisteredOutsideProd() {
		assertThat(this.context.getBeansOfType(ShutdownNoticeService.class))
				.as("a non-prod profile must not announce its stop to the chat")
				.isEmpty();
	}
}
