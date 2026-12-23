package capital.scalable.agent.ingest;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MonitorFixturesIT;
import capital.scalable.agent.jobs.service.JobMonitorService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the three ingests are scheduled, and the Jobs page lists each by its job name and live cadence")
class IngestJobsAreRegisteredTest extends MonitorFixturesIT {

	@Autowired
	private JobMonitorService jobs;

	@Test
	@DisplayName("snapshot, transactions and session mode each appear once, on a live cadence")
	void everyIngestIsScheduled() {
		List<JobMonitorService.Job> listed = this.jobs.jobs();

		for (String job : List.of("MonitorScheduleService.runScheduledCycle",
				"TradeHistorySyncScheduleService.sync", "SessionIngestService.ingest")) {
			assertThat(listed).as("%s is scheduled", job)
					.filteredOn(each -> each.key().endsWith(job)).hasSize(1)
					.first().satisfies(each -> assertThat(each.schedule()).startsWith("live agent."));
		}
	}
}
