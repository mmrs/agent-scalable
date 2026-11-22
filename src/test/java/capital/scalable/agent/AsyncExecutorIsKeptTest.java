package capital.scalable.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spring Boot builds its {@code applicationTaskExecutor} only while no other {@code Executor} bean
 * exists, and MCP's streamed answers run on it. One stray executor bean once switched it off.
 */
class AsyncExecutorIsKeptTest extends BaseIT {

	@Autowired
	private ApplicationContext context;

	@Test
	@DisplayName("the application task executor still exists, so no bean of ours has displaced it")
	void applicationTaskExecutorExists() {
		assertThat(this.context.containsBean("applicationTaskExecutor")).isTrue();
	}
}
