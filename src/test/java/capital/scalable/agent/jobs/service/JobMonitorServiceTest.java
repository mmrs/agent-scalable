package capital.scalable.agent.jobs.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.jobs.entity.JobRunEntity;
import capital.scalable.agent.jobs.repository.JobRunRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("each scheduled run is kept with its outcome and the warnings it logged")
class JobMonitorServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");

	@SuppressWarnings("unchecked")
	private final ObjectProvider<ScheduledTaskHolder> holders = mock(ObjectProvider.class);

	private final JobRunRepository runs = mock(JobRunRepository.class);

	private final List<JobRunEntity> saved = new ArrayList<>();

	private JobMonitorService jobs;

	private JobMonitorService jobs() {
		when(this.holders.orderedStream()).thenAnswer(call -> Stream.empty());
		when(this.runs.save(any())).thenAnswer(call -> {
			this.saved.add(call.getArgument(0));
			return call.getArgument(0);
		});
		this.jobs = new JobMonitorService(this.holders, Clock.fixed(NOW, ZoneOffset.UTC), this.runs,
				() -> new JobsProperties(Duration.ofDays(14)));
		return this.jobs;
	}

	@AfterEach
	void detach() {
		if (Objects.nonNull(this.jobs)) {
			this.jobs.destroy();
		}
	}

	private static Runnable named(String name, Runnable body) {
		return new Runnable() {
			@Override
			public void run() {
				body.run();
			}

			@Override
			public String toString() {
				return name;
			}
		};
	}

	@Test
	@DisplayName("a warning logged during a run marks it and is kept with it; a thrown error marks it failed")
	void runsAreKept() {
		JobMonitorService service = jobs();
		Logger log = LoggerFactory.getLogger("capital.scalable.agent.schedule.service.Example");

		service.decorator().decorate(named("a.Quiet.tick", () -> { })).run();
		service.decorator().decorate(named("a.Warns.tick", () -> log.warn("sync failed: timeout"))).run();
		assertThatThrownBy(() -> service.decorator().decorate(named("a.Throws.tick", () -> {
			throw new IllegalStateException("boom");
		})).run()).isInstanceOf(IllegalStateException.class);

		assertThat(this.saved).extracting(JobRunEntity::job, JobRunEntity::outcome).containsExactly(
				tuple("a.Quiet.tick", "ok"),
				tuple("a.Warns.tick", "warn"),
				tuple("a.Throws.tick", "error"));
		assertThat(this.saved.get(1).logs()).singleElement()
				.satisfies(line -> assertThat(line.message()).isEqualTo("sync failed: timeout"));
		assertThat(this.saved.getFirst().expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(14)));
	}

	@Test
	@DisplayName("a run that cannot be stored is dropped and the job goes on")
	void storeFailureIsContained() {
		JobMonitorService service = jobs();
		when(this.runs.save(any())).thenThrow(new IllegalStateException("database out"));

		assertThatCode(() -> service.decorator().decorate(named("a.Quiet.tick", () -> { })).run())
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a job is named in plain words where known")
	void names() {
		assertThat(JobMonitorService.name("capital.scalable.agent.schedule.service.MonitorScheduleService.tick"))
				.isEqualTo("📈 Monitor cycle");
		assertThat(JobMonitorService.name("x.y.Other.run")).isEqualTo("Other.run");
	}

	@Test
	@DisplayName("a job that throws on a real scheduler is kept as failed, though Spring catches it")
	void thrownOnTheSchedulerIsAFailure() throws Exception {
		JobMonitorService service = jobs();
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.setTaskDecorator(service.decorator());
		scheduler.setErrorHandler(service.errorHandler());
		scheduler.initialize();
		try {
			scheduler.schedule(named("a.Throws.tick", () -> {
				throw new IllegalStateException("boom");
			}), Instant.now()).get(5, TimeUnit.SECONDS);
			await(() -> !this.saved.isEmpty());
		}
		finally {
			scheduler.shutdown();
		}

		assertThat(this.saved).singleElement().satisfies(run -> {
			assertThat(run.outcome()).isEqualTo("error");
			assertThat(run.note()).isEqualTo("IllegalStateException");
		});
	}

	private static void await(BooleanSupplier done) throws InterruptedException {
		for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
			Thread.sleep(20);
		}
	}
}
