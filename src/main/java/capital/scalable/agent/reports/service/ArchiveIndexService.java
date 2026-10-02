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

	private static final DateTimeFormatter STAMP =
			DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	/** The date as a reader wants it, and the weekday that says whether a gap was a weekend. */
	private static final DateTimeFormatter ROW_DATE =
			DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter ROW_DAY =
			DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);

	private final ReportArchiveService archive;

	private final ZoneId zone;

	public ArchiveIndexService(ReportArchiveService archive, ZoneId zone) {
		this.archive = archive;
		this.zone = zone;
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
				case VOLUME -> "volume";
				case PROJECTION -> "projection";
				case MARKET -> "market";
				case ALERTS -> "alerts";
			};
		}

		String label() {
			return switch (this.kind) {
				case PORTFOLIO -> "Portfolio Brief";
				case PNL -> "Realized P&L";
				case VOLUME -> "Trading Volume";
				case PROJECTION -> "Projection";
				case MARKET -> "Market Report";
				case ALERTS -> "Alert Journal";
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
				+ "<span class=\"n\">" + count + "</span>"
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
	 * <p>{@code data-per-page} is a layout choice made against a phone's height, not a tunable.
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
			 .jump-volume { border-left-color:var(--muted); }
			 .jump-projection { border-left-color:var(--ink); }
			 .jump-market { border-left-color:var(--amber); }
			 .jump-alerts { border-left-color:var(--down); }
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

			 .rows { list-style:none; padding:0; margin:14px 0 0; }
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
			 .tag-pnl { color:var(--up); border-color:var(--up); }
			 .tag-volume { color:var(--muted); border-color:var(--muted); }
			 .tag-projection { color:var(--ink); border-color:var(--ink); }
			 .tag-market { color:var(--amber); border-color:var(--amber); }
			 .tag-alerts { color:var(--down); border-color:var(--down); }

			 .pager { display:flex; align-items:center; justify-content:center; gap:12px;
			          margin:16px 0 4px; }
			 .page { min-height:44px; padding:0 16px; font:13px/1 var(--text); color:var(--ink);
			         background:var(--card); border:1px solid var(--line); border-radius:10px;
			         cursor:pointer; }
			 .range { font-family:var(--mono); font-size:12px; color:var(--muted); }

			 .foot { margin:40px auto 0; padding:14px 16px 40px; border-top:1px solid var(--line);
			         font-size:11.5px; color:var(--muted); }
			 html:not(.js) .js-only, [hidden] { display:none !important; }
			</style></head>
			<body data-per-page="5">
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
				var rows = [].slice.call(document.querySelectorAll("#rows > li.row"));
				var chips = [].slice.call(document.querySelectorAll("#chips .chip"));
				var pager = document.getElementById("pager");
				var range = document.getElementById("range");
				var older = document.getElementById("older");
				var nomatch = document.getElementById("nomatch");
				var search = document.getElementById("q");
				var kind = "all";
				// The list opens short and grows on request: a phone wants the latest few, and
				// the rest is one tap away rather than a page flip.
				var shown = step;

				function text(el) { return el.getAttribute("data-text") || ""; }

				function matches(el, query, wanted) {
					if (wanted && wanted !== "all" && el.getAttribute("data-kind") !== wanted) {
						return false;
					}
					return !query || text(el).indexOf(query) >= 0;
				}

				function draw() {
					var query = search.value.trim().toLowerCase();

					var keep = rows.filter(function (row) {
						return matches(row, query, kind);
					});
					rows.forEach(function (row) { row.hidden = true; });
					keep.slice(0, shown).forEach(function (row) { row.hidden = false; });

					nomatch.hidden = keep.length > 0 || rows.length === 0;
					pager.hidden = keep.length <= shown;
					range.textContent = Math.min(shown, keep.length) + " of " + keep.length;
				}

				function reset() { shown = step; draw(); }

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

				if (chips.length) { chips[0].classList.add("on"); }
				draw();
			})();
			/*]]>*/
			</script>
			</body></html>
			""";
}
