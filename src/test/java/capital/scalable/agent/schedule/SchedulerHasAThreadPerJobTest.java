package capital.scalable.agent.schedule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import capital.scalable.agent.ingest.service.IngestSchedulerService;


import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every scheduled job has a thread of its own.
 *
 * <p>Boot's default pool is one thread for all of them, and the jobs then queue: the monitor's
 * one-minute cycle waits behind the ten-minute trade-history sync and misses consecutive cycles,
 * taking every price capture inside them with it.
 *
 * <p>Written as a rule rather than a number so it fails on the change that would reintroduce that
 * — a fifth {@code @Scheduled} method added while the pool stays at four.
 */
@DisplayName("the scheduler has a thread for every job")
class SchedulerHasAThreadPerJobTest {

	private static final Pattern POOL_SIZE = Pattern.compile(
			"task:\\s*\\n\\s*scheduling:\\s*\\n\\s*pool:\\s*\\n\\s*size:\\s*(\\d+)");

	/** Boot ignores the pool size entirely when this is on — see the assertion below. */
	private static final Pattern VIRTUAL_THREADS = Pattern.compile(
			"threads:\\s*\\n\\s*virtual:\\s*\\n\\s*enabled:\\s*true");

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	@Test
	@DisplayName("the configured pool covers every @Scheduled method")
	void thePoolCoversEveryJob() throws Exception {
		List<String> jobs = PRODUCTION_CLASSES.stream()
				.flatMap(type -> type.getMethods().stream())
				.filter(method -> method.isAnnotatedWith(Scheduled.class))
				.map(method -> method.getOwner().getSimpleName() + "#" + method.getName())
				.sorted()
				.toList();

		// The guard must be able to fail: an empty scan would pass against any pool size.
		assertThat(jobs).as("no @Scheduled methods found — the scan is broken, not clean")
				.isNotEmpty();

		String yaml = Files.readString(Path.of("src/main/resources/application.yaml"));

		// Checked first, or the pool size below is asserted for nothing. Boot's own metadata says
		// pool.size "Doesn't have an effect if virtual threads are enabled".
		//
		// The scheduler becomes SimpleAsyncTaskScheduler and the number is dead, while this test
		// keeps passing over a guarantee that has quietly gone.
		assertThat(VIRTUAL_THREADS.matcher(yaml).find())
				.as("virtual threads are on, so spring.task.scheduling.pool.size is ignored — "
						+ "bound the scheduler with spring.task.scheduling.simple.concurrency-limit "
						+ "and assert on that instead")
				.isFalse();

		Matcher configured = POOL_SIZE.matcher(yaml);
		assertThat(configured.find())
				.as("spring.task.scheduling.pool.size is unset, so Boot runs every job on one "
						+ "thread and they queue behind each other")
				.isTrue();

		// The ingests are triggered, not annotated, and each still needs a thread of its own.
		int total = jobs.size() + IngestSchedulerService.LIVE_JOBS;
		assertThat(Integer.parseInt(configured.group(1)))
				.as("%d scheduled job(s) — %s plus %d live ingests — sharing fewer threads, so one "
						+ "slow job delays the others", total, jobs, IngestSchedulerService.LIVE_JOBS)
				.isGreaterThanOrEqualTo(total);
	}
}
