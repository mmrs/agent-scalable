package capital.scalable.agent.reports.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.repository.AlertJournalRepository;

import org.springframework.util.StringUtils;

/**
 * A browsable page listing everything the agent has written.
 *
 * <p>{@code report_list} answers the same question as data, which is the right shape for a model
 * and the wrong shape for a person with a bookmark. Both are kept deliberately: the tool is how the
 * agent finds a report, this is how the user does, and neither substitutes for the other.
 *
 * <p>Regenerated on every render rather than appended to, so a report deleted by hand disappears
 * from the index instead of becoming a dead link.
 *
 * <p>Built for a phone: one chronological list, a filter row that fits a thumb, the latest few
 * first and the rest behind "Show older".
 *
 * <p>Every report is in the markup and the filter and buttons only hide rows, so with script refused
 * the page still lists everything.
 */
@Slf4j
public class ArchiveIndexService {

	static final String FILENAME = "index.html";

	/** How many days of the alert journal the page carries. */
	private static final int JOURNAL_SECTIONS = 60;

	private static final DateTimeFormatter STAMP =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	private static final DateTimeFormatter SECTION =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	/** The date as a reader wants it, and the weekday that says whether a gap was a weekend. */
	private static final DateTimeFormatter ROW_DATE =
			DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter ROW_DAY =
			DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);

	private final ReportArchiveService archive;

	private final ZoneId zone;

	private final AlertJournalRepository journal;

	public ArchiveIndexService(ReportArchiveService archive, ZoneId zone,
			AlertJournalRepository journal) {
		this.archive = archive;
		this.zone = zone;
		this.journal = journal;
	}

	/**
	 * Rewrite the index.
	 *
	 * <p>Never throws. The reports are the deliverable; failing a render because the table of
	 * contents could not be rewritten would lose the thing the user actually asked for.
	 */
	public void refresh() {
		try {
			Path root = this.archive.root();
			Files.createDirectories(root);
			Files.writeString(root.resolve(FILENAME), page(), StandardCharsets.UTF_8);
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Could not rewrite {}: {}", FILENAME, ex.getMessage());
		}
	}

	/** One report on disk, as the page needs it. */
	private record Row(ReportArchiveService.Kind kind, String href, LocalDate date,
			Instant modified) {

		String slug() {
			return switch (this.kind) {
				case PORTFOLIO -> "brief";
				case PNL -> "pnl";
				case MARKET -> "market";
			};
		}

		String label() {
			return switch (this.kind) {
				case PORTFOLIO -> "Portfolio Brief";
				case PNL -> "Realized P&L";
				case MARKET -> "Market Report";
			};
		}

		/** What the pager sorts on: the report's own day, with the write time breaking ties. */
		Instant order() {
			return Objects.isNull(this.date) ? this.modified
					: this.date.atStartOfDay(ZoneId.of("UTC")).toInstant();
		}
	}

	private String page() {
		List<Row> rows = rows();
		return HEAD
				+ header(rows)
				+ latest(rows)
				+ controls(rows)
				+ reportList(rows)
				+ alertSection()
				+ FOOT;
	}

	/** Every report of every kind, newest first. */
	private List<Row> rows() {
		List<Row> rows = new ArrayList<>();
		for (ReportArchiveService.Kind kind : ReportArchiveService.Kind.values()) {
			DateTimeFormatter pattern =
					DateTimeFormatter.ofPattern(this.archive.patternFor(kind), Locale.ENGLISH);
			for (ReportArchiveService.Stored stored : this.archive.list(kind)) {
				rows.add(new Row(kind, stored.name(), dateOf(stored.name(), pattern),
						stored.modified()));
			}
		}
		rows.sort(Comparator.comparing(Row::order).thenComparing(Row::modified).reversed());
		return rows;
	}

	/**
	 * The report's own date, read back out of its filename.
	 *
	 * <p>A brief rendered late on the 24th is still the 24th's brief; the file's modification time
	 * is not what the reader is scanning for.
	 *
	 * <p>Null when the name does not parse, and the row falls back to the filename rather than
	 * being skipped.
	 */
	private static LocalDate dateOf(String filename, DateTimeFormatter pattern) {
		try {
			return LocalDate.parse(filename, pattern);
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	private String header(List<Row> rows) {
		String count = rows.size() == 1 ? "1 report" : rows.size() + " reports";
		// The newest write rather than the clock: this class has no Clock, and "when did the agent
		// last write anything" is the question the line answers anyway.
		String newest = rows.stream().map(Row::modified).max(Comparator.naturalOrder())
				.map(at -> " · last written " + escape(STAMP.format(at.atZone(this.zone))))
				.orElse("");
		return """
				<header class="top">
				 <div class="wrap">
				  <div class="kicker">Scalable Portfolio Agent</div>
				  <h1>Briefs &amp; reports</h1>
				  <p class="dateline">""" + count + newest + """
				</p>
				 </div>
				</header>
				""";
	}

	/**
	 * The newest of each kind, as three buttons.
	 *
	 * <p>What the page is opened for most of the time is today's brief, and finding it in a list
	 * of sixty is work a phone should not ask for.
	 */
	private String latest(List<Row> rows) {
		StringBuilder cards = new StringBuilder();
		for (ReportArchiveService.Kind kind : ReportArchiveService.Kind.values()) {
			rows.stream().filter(row -> row.kind() == kind).findFirst().ifPresent(row ->
					cards.append("""
							  <a class="jump jump-""").append(row.slug()).append("\" href=\"")
							.append(escape(row.href())).append("\">")
							.append("<span class=\"jump-l\">").append(escape(row.label()))
							.append("</span><span class=\"jump-d\">").append(dateText(row))
							.append("</span></a>\n"));
		}
		return cards.isEmpty() ? "" : "<nav class=\"jumps wrap\">\n" + cards + "</nav>\n";
	}

	/**
	 * Search and the kind chips.
	 *
	 * <p>Marked {@code js-only}: they hide nothing without script, and a control that cannot work
	 * must not be shown working.
	 */
	private String controls(List<Row> rows) {
		StringBuilder chips = new StringBuilder();
		chips.append(chip("all", "All", rows.size()));
		for (ReportArchiveService.Kind kind : ReportArchiveService.Kind.values()) {
			List<Row> of = rows.stream().filter(row -> row.kind() == kind).toList();
			if (!of.isEmpty()) {
				chips.append(chip(of.getFirst().slug(), of.getFirst().label(), of.size()));
			}
		}
		chips.append(chip("alerts", "Alert log", -1));
		return """
				<div class="bar js-only">
				 <div class="wrap">
				  <label class="search">
				   <span class="sr">Filter</span>
				   <input id="q" type="search" inputmode="search" autocomplete="off"
				          placeholder="Filter by date or kind…">
				  </label>
				  <div class="chips" id="chips">
				""" + chips + """
				  </div>
				 </div>
				</div>
				""";
	}

	private static String chip(String slug, String label, int count) {
		return "   <button type=\"button\" class=\"chip\" data-kind=\"" + slug + "\">"
				+ escape(label)
				+ (count < 0 ? "" : "<span class=\"n\">" + count + "</span>")
				+ "</button>\n";
	}

	private String reportList(List<Row> rows) {
		StringBuilder items = new StringBuilder();
		for (Row row : rows) {
			String date = dateText(row);
			String time = TIME.format(row.modified().atZone(this.zone));
			items.append("  <li class=\"row\" data-kind=\"").append(row.slug())
					.append("\" data-text=\"")
					.append(escape((date + " " + row.label() + " " + stem(row.href()))
							.toLowerCase(Locale.ENGLISH)))
					.append("\">\n   <a href=\"").append(escape(row.href())).append("\">")
					.append("<span class=\"tag tag-").append(row.slug()).append("\">")
					.append(escape(row.label())).append("</span>")
					.append("<span class=\"when\">").append(date).append("</span>")
					.append("<span class=\"at\">").append(escape(time)).append("</span>")
					.append("</a>\n  </li>\n");
		}
		String empty = rows.isEmpty()
				? "  <li class=\"dim\">None yet.</li>\n"
				: "";
		return """
				<section id="reports" class="wrap">
				 <ul class="rows" id="rows">
				""" + items + empty + """
				 </ul>
				 <p class="nomatch" id="nomatch" hidden>Nothing matches that filter.</p>
				 <nav class="pager js-only" id="pager" hidden>
				  <button type="button" class="page" id="older">Show older</button>
				  <span class="range" id="range"></span>
				 </nav>
				</section>
				""";
	}

	private String dateText(Row row) {
		return Objects.isNull(row.date())
				? escape(stem(row.href()))
				: escape(ROW_DATE.format(row.date()) + " · " + ROW_DAY.format(row.date()));
	}

	/**
	 * The journal, rendered rather than linked.
	 *
	 * <p>It was a list of links to per-day markdown files. The journal lives in the database now,
	 * so there is no file to point at — and inlining it means the page carries the readings
	 * themselves rather than a promise of them.
	 *
	 * <p>A day at a time, folded shut: sixty days of readings open at once is a page nobody scrolls
	 * to the end of, and the summary line alone answers "did anything fire?".
	 */
	private String alertSection() {
		return """
				<section id="alerts" class="wrap">
				 <h2>Alert log</h2>
				 <ul class="alerts" id="alert-list">
				""" + alerts() + """
				 </ul>
				 <nav class="pager js-only" id="alert-pager" hidden>
				  <button type="button" class="page" id="more">Show older days</button>
				 </nav>
				</section>
				""";
	}

	private String alerts() {
		if (Objects.isNull(this.journal)) {
			return "  <li class=\"dim\">None yet.</li>\n";
		}
		List<AlertJournalEntity> sections;
		try {
			sections = this.journal.recent(JOURNAL_SECTIONS);
		}
		catch (RuntimeException ex) {
			// The index is a convenience; an unreachable database must not cost the reports above.
			return "  <li class=\"dim\">Unavailable.</li>\n";
		}
		if (sections.isEmpty()) {
			return "  <li class=\"dim\">None yet.</li>\n";
		}
		StringBuilder items = new StringBuilder();
		for (AlertJournalEntity section : sections) {
			StringBuilder body = new StringBuilder();
			StringBuilder text = new StringBuilder(section.at().format(SECTION));
			for (AlertJournalEntity.Entry entry : section.entries()) {
				body.append("   <li><span class=\"tag tag-").append(verdictSlug(entry.kind()))
						.append("\">").append(escape(entry.kind())).append("</span>")
						.append("<span class=\"who\">").append(escape(entry.name()))
						.append("</span><span class=\"said\">").append(escape(entry.headline()))
						.append("</span></li>\n");
				text.append(' ').append(entry.kind()).append(' ').append(entry.name())
						.append(' ').append(entry.headline());
			}
			int fired = section.entries().size();
			items.append("  <li class=\"alert\" data-text=\"")
					.append(escape(text.toString().toLowerCase(Locale.ENGLISH)))
					.append("\">\n   <details>\n    <summary><strong>")
					.append(escape(section.at().format(SECTION))).append("</strong>")
					.append("<span class=\"meta\">").append(escape(section.sessionMode()))
					.append(" · ").append(fired).append(fired == 1 ? " alert" : " alerts");
			if (StringUtils.hasText(section.gapNote())) {
				items.append(" · ").append(escape(section.gapNote()));
			}
			items.append("</span></summary>\n    <ul class=\"entries\">\n").append(body)
					.append("    </ul>\n   </details>\n  </li>\n");
		}
		return items.toString();
	}

	/** SELL and BUY read as opposite directions, so they are coloured as opposites. */
	private static String verdictSlug(String kind) {
		String upper = Objects.toString(kind, "").toUpperCase(Locale.ENGLISH);
		if (upper.contains("SELL")) {
			return "sell";
		}
		return upper.contains("BUY") ? "buy" : "flat";
	}

	private static String stem(String filename) {
		int dot = filename.lastIndexOf('.');
		return dot <= 0 ? filename : filename.substring(0, dot);
	}

	/** A filename is user data — a report named with an apostrophe must not break the page. */
	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
				.replace("\"", "&quot;");
	}

	/**
	 * The page's head, sharing the reports' own tokens so the archive and the documents in it read
	 * as one system rather than as a list page bolted onto them.
	 *
	 * <p>{@code data-per-page} and {@code data-alert-days} are layout choices made against a phone's
	 * height, not tunables.
	 */
	private static final String HEAD = """
			<!DOCTYPE html>
			<html lang="en"><head><meta charset="UTF-8">
			<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
			<meta name="color-scheme" content="light dark">
			<title>Portfolio Briefs</title>
			<script>document.documentElement.className = "js";</script>
			<style>
			 :root { --ink:#14171a; --muted:#6b7280; --line:#e5e7eb; --up:#0f7a3d; --down:#b3261e;
			         --bg:#fbfbfc; --card:#fff; --accent:#1d4ed8; --chip:#f3f4f6; --amber:#8a6100;
			         --text:'Verdana','Geneva','Tahoma',sans-serif;
			         --mono:'Consolas','SF Mono','Menlo','DejaVu Sans Mono','Roboto Mono',ui-monospace,
			                monospace; }
			 @media (prefers-color-scheme: dark) {
			  :root { --ink:#e8eaed; --muted:#9aa0a6; --line:#2b2f33; --up:#5bd18b; --down:#ef8b82;
			          --bg:#131517; --card:#1b1e21; --accent:#7aa2f7; --chip:#23272b; --amber:#e8c37a; }
			 }
			 * { box-sizing:border-box; }
			 body { margin:0; background:var(--bg); color:var(--ink); font:14px/1.55 var(--text);
			        -webkit-text-size-adjust:100%; }
			 .wrap { max-width:760px; margin:0 auto; padding:0 16px; }
			 .top { padding:26px 0 14px; }
			 .kicker { font-size:11px; letter-spacing:.12em; text-transform:uppercase;
			           color:var(--muted); }
			 h1 { font-size:24px; margin:6px 0 4px; font-weight:650; }
			 h2 { font-size:12px; letter-spacing:.08em; text-transform:uppercase; color:var(--muted);
			      margin:34px 0 10px; font-weight:650; }
			 .dateline, .dim, .nomatch { font-size:12.5px; color:var(--muted); margin:0; }
			 .sr { position:absolute; width:1px; height:1px; overflow:hidden; clip:rect(0 0 0 0); }
			 a { color:inherit; text-decoration:none; }

			 /* The newest of each kind, up top: the page is opened for today's brief far more often
			    than for anything else. */
			 .jumps { display:grid; gap:8px; grid-template-columns:repeat(auto-fit,minmax(150px,1fr));
			          margin:14px auto 4px; }
			 .jump { display:block; padding:12px 14px; border:1px solid var(--line); border-radius:12px;
			         background:var(--card); border-left:3px solid var(--accent); }
			 .jump:active { background:var(--chip); }
			 .jump-brief { border-left-color:var(--accent); }
			 .jump-pnl { border-left-color:var(--up); }
			 .jump-market { border-left-color:var(--amber); }
			 .jump-l { display:block; font-weight:650; font-size:13.5px; }
			 .jump-d { display:block; font-size:12px; color:var(--muted); font-family:var(--mono); }

			 /* Sticky, because the list is long enough that the filter would otherwise be a scroll
			    back to the top. */
			 .bar { position:sticky; top:0; z-index:5; background:var(--bg); padding:12px 0 10px;
			        border-bottom:1px solid var(--line); margin-top:18px; }
			 .search input { width:100%; font:16px/1.4 var(--text); color:var(--ink);
			                 background:var(--card); border:1px solid var(--line); border-radius:10px;
			                 padding:11px 12px; }
			 .search input:focus { outline:2px solid var(--accent); outline-offset:-1px; }
			 .chips { display:flex; gap:7px; margin-top:9px; overflow-x:auto; padding-bottom:2px;
			          scrollbar-width:none; }
			 .chips::-webkit-scrollbar { display:none; }
			 .chip { flex:0 0 auto; font:12px/1 var(--text); color:var(--muted); background:var(--chip);
			         border:1px solid transparent; border-radius:999px; padding:9px 12px;
			         cursor:pointer; white-space:nowrap; }
			 .chip .n { font-family:var(--mono); font-size:11px; opacity:.7; margin-left:6px; }
			 .chip.on { background:var(--accent); border-color:var(--accent); color:#fff; }
			 .chip.on .n { opacity:.85; }

			 .rows, .alerts, .entries { list-style:none; padding:0; margin:14px 0 0; }
			 .row a { display:flex; align-items:center; gap:10px; min-height:56px; padding:10px 14px;
			          background:var(--card); border:1px solid var(--line); border-radius:12px;
			          margin-bottom:8px; }
			 .row a:active { border-color:var(--accent); }
			 .when { font-family:var(--mono); font-size:13px; margin-left:auto; white-space:nowrap; }
			 .at { font-family:var(--mono); font-size:11.5px; color:var(--muted); white-space:nowrap;
			       min-width:36px; text-align:right; }
			 .tag { font-size:11px; letter-spacing:.04em; padding:4px 8px; border-radius:999px;
			        border:1px solid var(--line); color:var(--muted); white-space:nowrap; }
			 .tag-brief { color:var(--accent); border-color:var(--accent); }
			 .tag-pnl, .tag-buy { color:var(--up); border-color:var(--up); }
			 .tag-market { color:var(--amber); border-color:var(--amber); }
			 .tag-sell { color:var(--down); border-color:var(--down); }

			 .pager { display:flex; align-items:center; justify-content:center; gap:12px;
			          margin:16px 0 4px; }
			 .page { min-height:44px; padding:0 16px; font:13px/1 var(--text); color:var(--ink);
			         background:var(--card); border:1px solid var(--line); border-radius:10px;
			         cursor:pointer; }
			 .range { font-family:var(--mono); font-size:12px; color:var(--muted); }

			 .alert { background:var(--card); border:1px solid var(--line); border-radius:12px;
			          margin-bottom:8px; }
			 .alert summary { list-style:none; cursor:pointer; padding:13px 34px 13px 14px; font-size:13px;
			                  position:relative; }
			 .alert summary::-webkit-details-marker { display:none; }
			 .alert summary::after { content:"▾"; position:absolute; right:14px; top:50%;
			                         transform:translateY(-50%); color:var(--muted); font-size:11px; }
			 .alert details[open] summary::after { content:"▴"; }
			 .alert .meta { display:block; font-size:11.5px; color:var(--muted); margin-top:3px; }
			 .entries { margin:0; padding:0 14px 12px; }
			 .entries li { display:flex; align-items:baseline; gap:8px; flex-wrap:wrap;
			               padding:9px 0; border-top:1px solid var(--line); font-size:13px; }
			 .who { font-weight:650; }
			 .said { color:var(--muted); font-size:12.5px; flex:1 1 100%; }

			 .foot { margin:40px auto 0; padding:14px 16px 40px; border-top:1px solid var(--line);
			         font-size:11.5px; color:var(--muted); }
			 html:not(.js) .js-only, [hidden] { display:none !important; }
			</style></head>
			<body data-per-page="5" data-alert-days="3">
			""";

	/**
	 * Filtering and paging, over rows that are all present in the markup.
	 *
	 * <p>Written in the same plain ES5 the reports' own fragments use: these files have to keep
	 * working opened straight off disk, with no build step and no network behind them.
	 */
	private static final String FOOT = """
			<footer class="foot wrap">
			 Mechanical threshold rules, not investment advice. Every figure here came from the
			 agent's own tools.
			</footer>
			<script>
			/*<![CDATA[*/
			(function () {
				var step = parseInt(document.body.getAttribute("data-per-page"), 10) || 5;
				var alertStep = parseInt(document.body.getAttribute("data-alert-days"), 10) || 3;
				var rows = [].slice.call(document.querySelectorAll("#rows > li.row"));
				var alerts = [].slice.call(document.querySelectorAll("#alert-list > li.alert"));
				var chips = [].slice.call(document.querySelectorAll("#chips .chip"));
				var reports = document.getElementById("reports");
				var alertBox = document.getElementById("alerts");
				var pager = document.getElementById("pager");
				var range = document.getElementById("range");
				var older = document.getElementById("older");
				var more = document.getElementById("more");
				var alertPager = document.getElementById("alert-pager");
				var nomatch = document.getElementById("nomatch");
				var search = document.getElementById("q");
				var kind = "all";
				// Both lists open short and grow on request: a phone wants the latest few, and
				// the rest is one tap away rather than a page flip.
				var shown = step;
				var alertsShown = alertStep;

				function text(el) { return el.getAttribute("data-text") || ""; }

				function matches(el, query, wanted) {
					if (wanted && wanted !== "all" && el.getAttribute("data-kind") !== wanted) {
						return false;
					}
					return !query || text(el).indexOf(query) >= 0;
				}

				function draw() {
					var query = search.value.trim().toLowerCase();
					var onAlerts = kind === "alerts";
					// The alert log rides along with "All" and stands alone under its own chip;
					// under a report chip it is not what was asked for.
					reports.hidden = onAlerts;
					alertBox.hidden = !(onAlerts || kind === "all");

					var keep = rows.filter(function (row) {
						return matches(row, query, onAlerts ? "all" : kind);
					});
					rows.forEach(function (row) { row.hidden = true; });
					keep.slice(0, shown).forEach(function (row) { row.hidden = false; });

					nomatch.hidden = keep.length > 0 || rows.length === 0;
					pager.hidden = keep.length <= shown;
					range.textContent = Math.min(shown, keep.length) + " of " + keep.length;

					var kept = 0;
					alerts.forEach(function (day) {
						var hit = matches(day, query, null);
						day.hidden = !hit || kept >= alertsShown;
						if (hit) { kept++; }
					});
					alertPager.hidden = kept <= alertsShown;
				}

				function reset() { shown = step; alertsShown = alertStep; draw(); }

				chips.forEach(function (chip) {
					chip.addEventListener("click", function () {
						chips.forEach(function (other) { other.classList.remove("on"); });
						chip.classList.add("on");
						kind = chip.getAttribute("data-kind");
						reset();
						window.scrollTo(0, 0);
					});
				});
				search.addEventListener("input", reset);
				older.addEventListener("click", function () { shown += step; draw(); });
				more.addEventListener("click", function () { alertsShown += alertStep; draw(); });

				if (chips.length) { chips[0].classList.add("on"); }
				draw();
			})();
			/*]]>*/
			</script>
			</body></html>
			""";
}
