package capital.scalable.agent.jobs.service;

import org.springframework.scheduling.config.TriggerTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.Trigger;
import java.util.Set;
import capital.scalable.agent.jobs.Switchable;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
	@DisplayName("a run that cannot be stored is dropped and the job goes on; after the first, no history read follows")
	void storeFailureIsContained() {
		JobMonitorService service = jobs();
		when(this.runs.save(any())).thenThrow(new IllegalStateException("database out"));
		service.describeInnerJobs("a.Tick.tick", List.of(new JobMonitorService.InnerJob("report.pnl",
				"💹 P/L report", List.of("0 15 23 * * *"), true)), ZoneOffset.UTC);
		service.decorator().decorate(named("a.First.tick", () -> { })).run();
		clearInvocations(this.runs);

		assertThatCode(() -> service.decorator().decorate(named("a.Quiet.tick", () -> { })).run())
				.doesNotThrowAnyException();
		verify(this.runs, never()).findByStartAfterOrderByStartDesc(any());
		verify(this.runs, never()).findTop10ByJobOrderByStartDesc(any());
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

	@Test
	@DisplayName("jobs keep one order whatever their state, so a refresh never moves a card")
	void orderIsFixed() {
		assertThat(JobMonitorService.rankOf("x.MonitorScheduleService.tick"))
				.isLessThan(JobMonitorService.rankOf("x.DailyPnlNoticeService.tick"));
		assertThat(JobMonitorService.rankOf("x.Unknown.run"))
				.isGreaterThan(JobMonitorService.rankOf("x.DailyPnlNoticeService.tick"));
	}

	@Test
	@DisplayName("a run inside a job keeps its own warnings and outcome, and the outer run stays clean")
	void innerRunKeepsItsOwnLogs() {
		JobMonitorService service = jobs();
		Logger log = LoggerFactory.getLogger("capital.scalable.agent.schedule.service.Example");

		service.decorator().decorate(named("a.Tick.tick", () -> {
			JobMonitorService.InnerRun inner = service.startInner("report.market");
			log.warn("Scheduled market brief failed: limit");
			inner.finish(JobMonitorService.Outcome.ERROR, "failed: limit");
		})).run();

		assertThat(this.saved).extracting(JobRunEntity::job, JobRunEntity::outcome).containsExactly(
				tuple("report.market", "error"), tuple("a.Tick.tick", "ok"));
		assertThat(this.saved.getFirst().logs()).singleElement()
				.satisfies(line -> assertThat(line.message()).contains("market brief failed"));
		assertThat(this.saved.get(1).logs()).isEmpty();
	}

	@Test
	@DisplayName("an inner run stated ok but which logged a warning is kept as a warning, with it as the note")
	void innerWarningRaisesOk() {
		JobMonitorService service = jobs();
		Logger log = LoggerFactory.getLogger("capital.scalable.agent.schedule.service.Example");

		JobMonitorService.InnerRun inner = service.startInner("report.pnl");
		log.warn("Could not rewrite index.html");
		inner.finish(JobMonitorService.Outcome.OK, "generated");

		assertThat(this.saved).singleElement().satisfies(run -> {
			assertThat(run.outcome()).isEqualTo("warn");
			assertThat(run.note()).isEqualTo("Could not rewrite index.html");
		});
	}

	@Test
	@DisplayName("a warning from earlier in the day is still listed after ten clean runs pushed it off the recent ones")
	void theDaysWarningsOutliveTheLastTenRuns() {
		JobMonitorService service = jobs();
		Logger log = LoggerFactory.getLogger("capital.scalable.agent.schedule.service.Example");
		service.describeInnerJobs("a.Tick.tick", List.of(new JobMonitorService.InnerJob("report.pnl",
				"💹 P/L report", List.of("0 15 23 * * *"), true)), ZoneOffset.UTC);

		JobMonitorService.InnerRun warned = service.startInner("report.pnl");
		log.warn("1 cycle(s) were missed since the last run");
		warned.finish(JobMonitorService.Outcome.OK, "done");
		for (int each = 0; each < 12; each++) {
			service.startInner("report.pnl").finish(JobMonitorService.Outcome.OK, "done");
		}

		assertThat(service.jobs()).filteredOn(job -> job.key().equals("report.pnl")).singleElement()
				.satisfies(job -> {
					assertThat(job.runs()).hasSize(10).allSatisfy(run -> assertThat(run.outcome()).isEqualTo("ok"));
					assertThat(job.day().warned()).isEqualTo(1);
					assertThat(job.logs()).singleElement()
							.satisfies(line -> assertThat(line.message()).contains("missed"));
				});
	}

	@Test
	@DisplayName("described inner jobs list with their next run, off when switched off, running while they run")
	void innerJobsAreDescribedByPush() {
		JobMonitorService service = jobs();
		service.describeInnerJobs("a.Tick.tick", List.of(
				new JobMonitorService.InnerJob("report.pnl", "💹 P/L report", List.of("0 15 23 * * *"), true),
				new JobMonitorService.InnerJob("report.volume", "📊 Volume report", List.of("0 15 23 * * *"),
						false)), ZoneOffset.UTC);

		JobMonitorService.InnerRun run = service.startInner("report.pnl");
		List<JobMonitorService.Job> listed = service.jobs();
		run.finish(JobMonitorService.Outcome.OK, "generated");

		assertThat(listed).anySatisfy(job -> {
			assertThat(job.key()).isEqualTo("report.pnl");
			assertThat(job.state()).isEqualTo("running");
			assertThat(job.next()).isEqualTo(Instant.parse("2026-11-22T23:15:00Z"));
		}).anySatisfy(job -> {
			assertThat(job.key()).isEqualTo("report.volume");
			assertThat(job.state()).isEqualTo("off");
			assertThat(job.next()).isNull();
		});
		assertThat(service.jobs()).anySatisfy(job -> {
			assertThat(job.key()).isEqualTo("report.pnl");
			assertThat(job.state()).isEqualTo("ok");
		});
	}

	@Test
	@DisplayName("a job switched off reads as off, and its look at the setting is not kept as a run")
	void switchedOffIsNotARun() {
		JobMonitorService service = jobs();
		boolean[] on = { false };
		class Live implements Trigger, Switchable {
			@Override
			public Instant nextExecution(TriggerContext context) {
				return NOW;
			}

			@Override
			public boolean enabled() {
				return on[0];
			}
		}
		Runnable job = named("a.Live.tick", () -> { });
		ScheduledTask scheduled = mock(ScheduledTask.class);
		when(scheduled.getTask()).thenReturn(new TriggerTask(job, new Live()));
		ScheduledTaskHolder holder = () -> Set.of(scheduled);
		when(this.holders.orderedStream()).thenAnswer(call -> Stream.of(holder));

		service.decorator().decorate(job).run();
		assertThat(this.saved).isEmpty();
		assertThat(service.jobs()).singleElement().satisfies(each -> assertThat(each.state()).isEqualTo("off"));

		on[0] = true;
		service.decorator().decorate(job).run();
		assertThat(this.saved).hasSize(1);
	}
}
