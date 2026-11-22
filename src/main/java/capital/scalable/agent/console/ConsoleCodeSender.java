package capital.scalable.agent.console;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import com.mongodb.MongoException;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs code sends off the request thread, one at a time, which is plenty for one user.
 *
 * <p>Its own type rather than an {@code Executor} bean: any {@code Executor} bean switches off Spring
 * Boot's {@code applicationTaskExecutor}, which MCP's streamed answers run on.
 */
@Slf4j
public class ConsoleCodeSender implements AutoCloseable {

	private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "console-code-sender");
		thread.setDaemon(true);
		return thread;
	});

	/**
	 * Runs the task in turn. A failure is logged here, where a thread's own handler would only print
	 * it; a task offered after shutdown is dropped and logged, so the answer to the request that
	 * offered it is the same as for any other.
	 *
	 * @return whether the task was taken, for a caller holding a claim it must free
	 */
	public boolean submit(Runnable task) {
		try {
			this.executor.execute(() -> {
				try {
					task.run();
				}
				catch (RuntimeException ex) {
					// By kind and Mongo's error code, never the message: it can echo the address.
					log.warn("Console code task failed: {}{}", ex.getClass().getSimpleName(),
							mongoCode(ex));
				}
			});
			return true;
		}
		catch (RejectedExecutionException ex) {
			log.warn("Console code task dropped: the sender is shutting down");
			return false;
		}
	}

	/** Mongo's error code from under Spring's wrapping, which is where it sits. */
	private static String mongoCode(Throwable ex) {
		for (Throwable cause = ex; Objects.nonNull(cause); cause = cause.getCause()) {
			if (cause instanceof MongoException mongo) {
				return " (Mongo code " + mongo.getCode() + ")";
			}
			if (cause.getCause() == cause) {
				break;
			}
		}
		return "";
	}

	@Override
	public void close() {
		this.executor.shutdown();
	}
}
