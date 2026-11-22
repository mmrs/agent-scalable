package capital.scalable.agent.console;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("the console's code sender")
class ConsoleCodeSenderTest {

	@Test
	@DisplayName("a failing task does not stop the next, and a task after shutdown is dropped quietly")
	void failuresAndShutdownStayQuiet() throws Exception {
		ConsoleCodeSender sender = new ConsoleCodeSender();
		CountDownLatch ran = new CountDownLatch(1);

		sender.submit(() -> {
			throw new IllegalStateException("store failed");
		});
		sender.submit(ran::countDown);
		assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();

		sender.close();
		assertThatCode(() -> sender.submit(() -> { })).doesNotThrowAnyException();
	}
}
