package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.reports.model.PortfolioReport;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Six change columns is more than one reading wants, so the reader chooses which to see.
 *
 * <p>The columns are hidden rather than removed, which matters more than it looks: the sorting
 * fragment addresses cells by position, so dropping one would leave every later column sorting by
 * its neighbour — silently, and only for readers who had changed the default.
 */
@DisplayName("the brief's change columns are the reader's to choose")
class BriefColumnPickerTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

	/** As configuration would name them: four spans, the first two visible. */
	private static final List<PriceWindow> WINDOWS = PriceWindow.from(List.of(1, 7, 30, 365));

	private static final List<String> DEFAULTS = List.of("D1", "D7");

	private static PortfolioReport report() {
		return new PortfolioReport(LocalDate.of(2026, 8, 22), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new BigDecimal("1000"), new BigDecimal("100"),
				new BigDecimal("50"), new BigDecimal("5"),
				List.of(), List.of(), List.of(), ReportFindings.none(), true,
				LocalTime.NOON, 5, null, null,
				List.of(new WatchItem("US9", "Delta Inc", "DLT",
						new BigDecimal("42.10"), "EUR", false)),
				Map.of(), WINDOWS, DEFAULTS);
	}

	private String html() {
		return this.renderer.render(report(), Map.of());
	}

	@Test
	@DisplayName("the dropdown offers the windows and nothing else")
	void everyColumnIsOfferedToTheReader() {
		String html = html();

		for (PriceWindow window : WINDOWS) {
			assertThat(html)
					.as("%s must be toggleable", window.label())
					.contains("data-toggle=\"" + window.key() + "\"");
			assertThat(html)
					.as("the low–high is one switch, not one per window")
					.doesNotContain("data-toggle=\"" + window.extremesKey() + "\"");
		}
		assertThat(html).contains("data-range-toggle");
	}

	@Test
	@DisplayName("the cells carry the marker the toggle addresses them by")
	void cellsAreTagged() {
		String html = html();

		for (PriceWindow window : WINDOWS) {
			assertThat(html).contains("data-col=\"" + window.key() + "\"");
			assertThat(html)
					.as("the range lives inside the window's own column, not beside it")
					.doesNotContain("data-col=\"" + window.extremesKey() + "\"");
		}
	}

	@Test
	@DisplayName("a visible column arrives already ticked, without waiting for script")
	void defaultColumnsAreCheckedInTheMarkup() {
		String html = html();

		// The bug this pins: nothing rendered `checked`, so the script alone decided — and a
		// stored choice naming the previous key scheme unticked every box while the server had
		// meant two of them to be on.
		assertThat(html)
				.as("D1 is a default column and must render checked")
				.containsPattern("data-toggle=\"D1\"[^>]*checked");
		assertThat(html)
				.as("D30 is not a default column and must not")
				.doesNotContainPattern("data-toggle=\"D30\"[^>]*checked");
	}

	@Test
	@DisplayName("a hidden column is hidden in the markup, not merely unticked")
	void nonDefaultColumnsAreHiddenServerSide() {
		String html = html();

		// Rendering the checkbox state without the column state let the two disagree: every
		// column showed while two boxes were ticked, until the script caught up — and forever
		// if it never ran.
		assertThat(html)
				.as("D30 is not a default column and must arrive hidden")
				.containsPattern("(?s)<t[hd][^>]*data-col=\"D30\"[^>]*class=\"[^\"]*off");
		assertThat(html)
				.as("D1 is a default column and must arrive visible")
				.doesNotContainPattern("(?s)<t[hd][^>]*data-col=\"D1\"[^>]*class=\"[^\"]*off");
	}

	@Test
	@DisplayName("the picker works with no script, because that is how it is read")
	void thePickerIsCssOnly() {
		String html = html();

		// Telegram's viewer strips <script>. A picker built only on JavaScript renders its
		// checkboxes there and does nothing at all when they are ticked.
		for (PriceWindow window : WINDOWS) {
			assertThat(html)
					.as("%s needs an id the stylesheet can address", window.label())
					.contains("id=\"col-" + window.key() + "\"");
			assertThat(html)
					.as("%s needs a rule for each state", window.label())
					.contains("body:has(#col-" + window.key() + ":checked) [data-col="
							+ window.key() + "]{display:table-cell}")
					.contains("body:has(#col-" + window.key() + ":not(:checked)) [data-col="
							+ window.key() + "]{display:none}");
		}
		assertThat(html).contains("body:has(#col-range:checked) .rng{display:block}");
	}

	@Test
	@DisplayName("the generated selectors are unquoted, or a style block would break them")
	void generatedSelectorsSurviveBeingRawText() {
		// A <style> element is raw text: an escaped quote arrives as &quot; and the rule is dead.
		assertThat(html())
				.doesNotContain("[data-col=&quot;")
				.doesNotContain("data-col=\\\"D1\\\"]{display");
	}

	@Test
	@DisplayName("a stored choice naming columns this page lacks is discarded, not obeyed")
	void staleStoredKeysFallBackToTheDefault() {
		// Windows are configuration, so yesterday's stored keys can name nothing on today's page.
		// Taken literally that hides every change column with no clue why.
		assertThat(html())
				.contains("usable.length > 0 ? usable : null");
	}

	@Test
	@DisplayName("the columns follow configuration, so an added window needs no code")
	void theWindowsAreWhateverWasConfigured() {
		assertThat(html())
				.as("a span nobody configured must not appear")
				.doesNotContain("data-toggle=\"D90\"")
				.contains("data-toggle=\"D365\"")
				.contains("1d").contains("7d").contains("30d").contains("365d");
	}

	@Test
	@DisplayName("the default selection comes from the server, not from the script")
	void theDefaultComesFromConfiguration() {
		assertThat(html())
				.as("a default hard-coded in the script would disagree with the columns rendered")
				.contains("data-default=\"D1,D7\"")
				.doesNotContain("var DEFAULT = [");
	}

	@Test
	@DisplayName("the low–high renders inside each column, hidden until asked for")
	void theRangeIsASubLineInTheSameColumn() {
		assertThat(html())
				.contains("data-range")
				.contains("class=\"rng\"");
	}

	@Test
	@DisplayName("year-to-date is offered alongside the day spans")
	void yearToDateIsOfferedToo() {
		assertThat(html())
				.as("YTD measures from 31 December, which no number of days expresses")
				.contains("data-toggle=\"YTD\"")
				.contains("data-col=\"YTD\"");
	}

	@Test
	@DisplayName("columns are hidden, never removed, so sorting keeps addressing the right cell")
	void columnsAreHiddenNotRemoved() {
		String html = html();

		assertThat(html)
				.as("removing a cell would shift every later column's sort index")
				.contains("cell.classList.toggle(\"off\", !shown);")
				.doesNotContain("removeChild")
				.doesNotContain(".remove()");
	}

	@Test
	@DisplayName("the picker and the sort work together where no script runs")
	void sortsWithoutLosingThePicker() {
		// They could not, once: reordering rows needs a fixed number of grid tracks and the
		// picker changes how many columns show. An unticked column is collapsed rather than
		// removed, so the track count holds and both controls survive.
		String html = html();

		assertThat(html).contains("<table class=\"sortable csssort\" id=\"hold-grid\">")
				.contains("<table class=\"sortable csssort\" id=\"watch-grid\">");
		assertThat(html).contains("#hold-grid{grid-template-columns:")
				.contains("#watch-grid{grid-template-columns:");
		// Collapsed, never removed — the assertion that the two can coexist at all.
		assertThat(html).contains("table.csssort [data-col=D30]{display:block;width:0;")
				.doesNotContain("table.csssort [data-col=D30]{display:none");
		// The picker's own rules are untouched.
		assertThat(html).contains("body:has(#col-D30:checked) [data-col=D30]{display:table-cell}");
		// And the header still says nothing it cannot do: the script-only arrows stay off.
		assertThat(html).contains("html:not(.js) th.sort::after { content:none; }")
				.contains("html:not(.js) th.sort { cursor:default; }");
	}

	@Test
	@DisplayName("the grid holds its columns on an engine that cannot parse :has()")
	void keepsTheColumnsAlignedWithoutHas() {
		// The picker's rules are all :has(). An engine that drops them leaves .off at its plain
		// display:none, every row then hands the grid fewer cells than it has tracks, and the
		// rows bleed sideways — a name under "Value", a verdict under "Price".
		//
		// That reads as corrupt data, so the collapse preventing it must never use :has() itself.
		String html = html();

		String collapse = "html:not(.js) table.csssort .off { display:block; width:0;";
		assertThat(html).contains(collapse);
		assertThat(html.substring(html.indexOf(collapse), html.indexOf("}", html.indexOf(collapse))))
				.as("the rule that saves the layout cannot depend on the thing that may be absent")
				.doesNotContain(":has(");
	}

	@Test
	@DisplayName("a browser that refuses storage still renders and still toggles")
	void storageFailureIsSurvivable() {
		// A brief opened from a mail attachment is a file:// origin, where some browsers throw on
		// localStorage. The choice may not outlive the tab; the report must still work.
		assertThat(html())
				.contains("catch (e)")
				.contains("window.localStorage");
	}
}
