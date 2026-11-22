package capital.scalable.agent.jobs.config;

import java.time.Clock;
import java.util.function.Supplier;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import capital.scalable.agent.config.JobsProperties;
import capital.scalable.agent.jobs.repository.JobRunRepository;
import capital.scalable.agent.jobs.service.JobMonitorService;

/** The scheduled jobs' run history, recorded on the scheduler and read by the console's Jobs page. */
@Configuration
public class JobsConfiguration {

	@Bean
	JobMonitorService jobMonitorService(ObjectProvider<ScheduledTaskHolder> holders, Clock clock,
			JobRunRepository runs, Supplier<JobsProperties> properties) {
		return new JobMonitorService(holders, clock, runs, properties);
	}

	@Bean
	ThreadPoolTaskSchedulerCustomizer jobRunRecorder(JobMonitorService jobs) {
		return scheduler -> {
			scheduler.setTaskDecorator(jobs.decorator());
			scheduler.setErrorHandler(jobs.errorHandler());
		};
	}
}
