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
import capital.scalable.agent.reports.model.ReportDocument.Column;
import capital.scalable.agent.reports.model.ReportDocument.Table;
import capital.scalable.agent.reports.model.ReportFindings;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** Six change columns is more than one reading wants, so the reader chooses which to see. */
@DisplayName("the brief's change columns are the reader's to choose")
class BriefColumnPickerTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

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

	private Table watchlist() {
		return (Table) this.documents.of(report()).blocks().stream().filter(Table.class::isInstance).toList().getLast();
	}

	private List<Column> changes() {
		return watchlist().columns().stream().filter(Column::optional).toList();
	}

	@Test
	@DisplayName("every configured window is offered, year-to-date included, and no other")
	void everyWindowIsOffered() {
		assertThat(changes()).extracting(Column::label).containsExactly("1d", "7d", "30d", "365d", "YTD");
	}

	@Test
	@DisplayName("the columns that start shown are the configured ones")
	void defaultsComeFromConfiguration() {
		assertThat(changes()).filteredOn(Column::shown).extracting(Column::label).containsExactly("1d", "7d");
	}

	@Test
	@DisplayName("a hidden column still has its cell, so every row fits its headings")
	void hiddenColumnsKeepTheirCells() {
		Table table = watchlist();
		assertThat(table.rows()).allMatch(row -> row.cells().size() == table.columns().size());
	}

	@Test
	@DisplayName("the low–high is one switch and a line inside each window's cell, not columns of its own")
	void theRangeIsASubLine() {
		assertThat(watchlist().subs()).isEqualTo("Low – high");
		assertThat(watchlist().rows().getFirst().cells().subList(2, 7)).allMatch(cell -> cell.sub() != null);
	}
}
