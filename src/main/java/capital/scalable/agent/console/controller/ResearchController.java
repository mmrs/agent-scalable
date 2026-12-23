package capital.scalable.agent.console.controller;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.Optional;

import capital.scalable.agent.reports.service.BriefDocuments;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.service.ResearchStoreService;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * The market and portfolio briefs as stored by their runs, latest and past, failed runs with their
 * reasons. Opening one shows the stored findings beside figures read from the stores now.
 */
@Controller
public class ResearchController {

	/** One run in the list. */
	public record Row(String kind, String day, String at, String status, String reason, String by,
			String modes, String path, String label, String time) {
	}

	private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", Locale.ROOT);

	private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

	private final ResearchStoreService store;

	private final BriefDocuments briefs;

	private final ZoneId zone;

	public ResearchController(ResearchStoreService store, BriefDocuments briefs, ZoneId localZone) {
		this.store = store;
		this.briefs = briefs;
		this.zone = localZone;
	}

	/** The old combined page: each brief has its own page under Reports now. */
	@GetMapping("/console/research")
	String index() {
		return "redirect:/console/reports";
	}

	/** The earlier address of one brief's runs; the page is in the app now. */
	@GetMapping("/console/research/{kind}")
	String runs(@PathVariable String kind, HttpServletRequest request) {
		return AppController.moved(request, "research", kind);
	}

	/** One brief's runs as {@code /console/api/research/{kind}} answers them; {@code latest} is an index, -1 for none. */
	public record RunsData(List<Row> runs, int latest, String zone) {
	}

	@GetMapping("/console/api/research/{kind}")
	@ResponseBody
	RunsData data(@PathVariable String kind) {
		ResearchKind parsed = parse(kind);
		if (Objects.isNull(parsed)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		List<Row> runs = rows(parsed);
		// By position, not by address: two runs on one day share an address and would both be "latest".
		return new RunsData(runs, IntStream.range(0, runs.size()).filter(i -> Objects.nonNull(runs.get(i).path()))
				.findFirst().orElse(-1), this.zone.getId());
	}

	/** The earlier address of one stored brief; the page is in the app now. */
	@GetMapping("/console/research/{kind}/{day}")
	String one(@PathVariable String kind, @PathVariable String day, HttpServletRequest request) {
		return AppController.moved(request, "research", kind, day);
	}

	/** Where a brief was a page of its own HTML; the app draws it now. */
	@GetMapping("/console/research/{kind}/latest/content")
	String latestContent(@PathVariable String kind, HttpServletRequest request) {
		return AppController.moved(request, "research", kind, "latest");
	}

	@GetMapping("/console/research/{kind}/{day}/content")
	String content(@PathVariable String kind, @PathVariable String day, HttpServletRequest request) {
		return AppController.moved(request, "research", kind, day);
	}

	/** One stored brief as the app draws it: by its id, a day's last, or the {@code latest}. */
	@GetMapping("/console/api/research/{kind}/{day}")
	@ResponseBody
	ReportDocument document(@PathVariable String kind, @PathVariable String day) {
		ResearchKind parsed = parse(kind);
		if (Objects.isNull(parsed)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		Optional<ResearchEntity> stored = "latest".equals(day) ? this.store.latest(parsed)
				: this.store.byId(parsed, day).or(() -> this.store.forDay(parsed, date(day)));
		if (parsed == ResearchKind.PORTFOLIO) {
			// Still today's figures without its research, which the document then says is missing.
			return this.briefs.portfolio(stored.orElse(null));
		}
		return this.briefs.market(stored.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
	}

	private static LocalDate date(String day) {
		try {
			return LocalDate.parse(day);
		}
		catch (DateTimeParseException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
	}

	/** The kind a path names, or null for one that does not exist. */
	private static ResearchKind parse(String kind) {
		try {
			return ResearchKind.valueOf(kind.toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private List<Row> rows(ResearchKind kind) {
		return this.store.history(kind).stream().limit(60).map(this::row).toList();
	}

	private Row row(ResearchEntity each) {
		String by = Objects.isNull(each.provider()) ? "run by hand"
				: each.provider() + (Objects.isNull(each.model()) ? "" : " · " + each.model());
		String checked = Objects.isNull(each.sessionCheckedAt()) ? "never checked"
				: "checked " + AT.format(each.sessionCheckedAt().atZone(this.zone));
		return new Row(each.kind().name().toLowerCase(Locale.ROOT), each.day(), at(each.producedAt()),
				each.status(), each.reason(), by,
				each.sessionMode() + " (" + checked + ") · agent " + each.agentMode(),
				each.failed() ? null : "/console/research/" + each.kind().name().toLowerCase(Locale.ROOT)
						+ "/" + each.id(),
				LABEL.format(LocalDate.parse(each.day())), TIME.format(each.producedAt().atZone(this.zone)));
	}

	private String at(Instant instant) {
		return AT.format(instant.atZone(this.zone));
	}
}
