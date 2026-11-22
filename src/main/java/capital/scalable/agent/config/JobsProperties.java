package capital.scalable.agent.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The scheduled jobs' run history, kept in the database for the console's Jobs page. */
@Validated
@ConfigurationProperties(prefix = "agent.jobs")
public record JobsProperties(

		/** How long a run is kept; read at each run, so a change applies to the next one written. */
		@NotNull(message = "agent.jobs.keep-runs-for is required")
		Duration keepRunsFor) implements Supplier<JobsProperties> {

	@Override
	public JobsProperties get() {
		return this;
	}
}
