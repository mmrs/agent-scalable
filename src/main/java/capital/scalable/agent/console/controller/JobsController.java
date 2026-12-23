package capital.scalable.agent.console.controller;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import capital.scalable.agent.jobs.service.JobMonitorService;
import capital.scalable.agent.jobs.service.JobMonitorService.Job;
import capital.scalable.agent.jobs.service.JobMonitorService.Outcome;
import capital.scalable.agent.jobs.service.JobMonitorService.Run;

/** Every scheduled job: when it last ran and how, when it runs next, and what it warned. Read-only. */
@Controller
public class JobsController {

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM. HH:mm:ss",
			Locale.ROOT);

	private static final Map<String, String> STATES = Map.of(Outcome.OK.stored(), "✅ OK",
			Outcome.WARN.stored(), "⚠️ Warning", Outcome.ERROR.stored(), "❌ Error", JobMonitorService.RUNNING, "⏳ Running", JobMonitorService.WAITING, "💤 Not run yet",
			JobMonitorService.OFF, "⏸️ Off");

	/** One run as the page shows it. */
	public record RunView(String at, String ago, String took, String outcome, String note) {
	}

	/** One job as the page shows it. */
	public record JobView(String name, String schedule, String next, String nextIn, String state,
			String stateLabel, RunView last, List<RunView> runs, List<Map<String, String>> logs,
			long dayRuns, long dayWarned, long dayFailed) {
	}

	/** What the page draws, as {@code /console/api/jobs} answers it. */
	public record JobsData(List<JobView> jobs, long scheduled, long failing, long warning, long running, String
			now, String zone) {
	}

	private final JobMonitorService jobs;

	private final ZoneId zone;

	private final Clock clock;

	public JobsController(JobMonitorService jobs, ZoneId localZone, Clock clock) {
		this.jobs = jobs;
		this.zone = localZone;
		this.clock = clock;
	}

	/** The earlier address of the page, which is in the app now; its data is {@code /console/api/jobs}. */
	@GetMapping("/console/jobs")
	String page(HttpServletRequest request) {
		return AppController.moved(request, "jobs");
	}

	@GetMapping("/console/api/jobs")
	@ResponseBody
	JobsData data() {
		List<Job> all = this.jobs.jobs();
		List<JobView> views = all.stream().map(this::view).toList();
		// One snapshot for the cards and the count; a tick running a report is counted once, as it.
		return new JobsData(views,
				views.stream().filter(job -> !job.state().equals(JobMonitorService.OFF)).count(),
				views.stream() .filter(job -> job.state().equals(Outcome.ERROR.stored())).count(),
				views.stream() .filter(job -> job.state().equals(Outcome.WARN.stored())).count(),
				all.stream() .filter(job -> job.state().equals(JobMonitorService.RUNNING) && !job.hostsRunning()).count(),
				STAMP.format(this.clock.instant().atZone(this.zone)),
				this.zone.getId());
	}

	private JobView view(Job job) {
		Instant now = this.clock.instant();
		return new JobView(job.name(), job.schedule(),
				Objects.isNull(job.next()) ? "" : STAMP.format(job.next().atZone(this.zone)),
				Objects.isNull(job.next()) ? "not scheduled" : "in " + span(Duration.between(now, job.next())),
				job.state(), STATES.getOrDefault(job.state(), job.state()), run(job.last(), now),
				job.runs().stream().map(each -> run(each, now)).toList(),
				job.logs().stream().map(line -> Map.of("at", STAMP.format(line.at().atZone(this.zone)),
						"level", line.level(), "message", line.message())).toList(),
				job.day().runs(), job.day().warned(), job.day().failed());
	}

	private RunView run(Run run, Instant now) {
		if (Objects.isNull(run)) {
			return null;
		}
		return new RunView(STAMP.format(run.start().atZone(this.zone)),
				span(Duration.between(run.start(), now)) + " ago",
				Objects.isNull(run.took()) ? "" : took(run.took()), run.outcome(),
				Objects.toString(run.note(), ""));
	}

	/** A span in its largest two units: "3 min", "2 h 5 min", "1 d 4 h". */
	static String span(Duration span) {
		long seconds = Math.max(0, span.getSeconds());
		if (seconds < 60) {
			return seconds + " s";
		}
		long minutes = seconds / 60;
		if (minutes < 60) {
			return minutes + " min";
		}
		long hours = minutes / 60;
		if (hours < 24) {
			return hours + " h" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " min");
		}
		return hours / 24 + " d" + (hours % 24 == 0 ? "" : " " + hours % 24 + " h");
	}

	static String took(Duration took) {
		long millis = took.toMillis();
		return millis < 1000 ? millis + " ms"
				: String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
	}
}
