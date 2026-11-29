package capital.scalable.agent.broker.client;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A report states what it cost, and the monitor reads in the same minute on its own thread: its
 * calls were printed on a projection that made none, on 26.11.2026.
 */
@DisplayName("a thread's call count holds its own reads, not another thread's")
class CallCountIsPerThreadTest {

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(
			List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker overview"));

	@Test
	@DisplayName("a read on another thread moves the total but not this thread's count")
	void anotherThreadsReadIsNotMine() throws InterruptedException {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		long mine = client.invocationCountOnThisThread();
		long total = client.invocationCount();

		Thread monitor = new Thread(() -> client.run("broker holdings"));
		monitor.start();
		monitor.join();
		client.run("broker overview");

		assertThat(client.invocationCountOnThisThread() - mine).isEqualTo(1);
		assertThat(client.invocationCount() - total).isEqualTo(2);
	}
}
