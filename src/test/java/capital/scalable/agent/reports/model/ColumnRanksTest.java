package capital.scalable.agent.reports.model;

import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A rank is what lets CSS reorder rows with no script, so what it does with ties and with a
 * figure the broker never sent is the whole of its behaviour.
 */
class ColumnRanksTest {

	private record Row(String name, Integer figure) {
	}

	@Test
	@DisplayName("each column's rank is a distinct position, and the styles align to the rows")
	void ranksEveryRowInEveryColumn() {
		List<Row> rows = List.of(new Row("Beta", 3), new Row("Alpha", 1), new Row("Gamma", 2));

		List<String> styles = ColumnRanks.of(rows, List.of(
				ColumnRanks.byName(Row::name), ColumnRanks.byFigure(Row::figure)));

		assertThat(styles).containsExactly("--c0:2;--c1:3;", "--c0:1;--c1:1;", "--c0:3;--c1:2;");
	}

	@Test
	@DisplayName("rows a column cannot separate keep the order the server put them in")
	void keepsDocumentOrderForTies() {
		// Otherwise a tied pair changes places between two reports with no figure having moved.
		List<Row> rows = List.of(new Row("First", 5), new Row("Second", 5), new Row("Third", 5));

		List<String> styles = ColumnRanks.of(rows, List.of(ColumnRanks.byFigure(Row::figure)));

		assertThat(styles).containsExactly("--c0:1;", "--c0:2;", "--c0:3;");
	}

	@Test
	@DisplayName("a figure the broker never sent sorts as unknown, not as nothing")
	void filesUnknownBelowEveryFigure() {
		// Filed among the small values it would claim the broker answered and answered nothing —
		// the same choice the page's own comparator makes with -Infinity.
		List<Row> rows = List.of(new Row("Known", 4), new Row("Unknown", null), new Row("Zero", 0));

		List<String> styles = ColumnRanks.of(rows, List.of(ColumnRanks.byFigure(Row::figure)));

		assertThat(styles).containsExactly("--c0:3;", "--c0:1;", "--c0:2;");
	}

	@Test
	@DisplayName("names order as a reader reads them, not by code point")
	void ordersNamesForAReader() {
		// Ö sorts with O; by code point it would land after Z, and a lowercase name before A.
		List<Row> rows = List.of(new Row("Zeta", 1), new Row("Ölsaat", 1), new Row("alpha", 1));

		List<String> styles = ColumnRanks.of(rows, List.of(ColumnRanks.byName(Row::name)));

		assertThat(styles).containsExactly("--c0:3;", "--c0:2;", "--c0:1;");
	}

	@Test
	@DisplayName("no rows produces no styles rather than an empty declaration")
	void handlesAnEmptyTable() {
		assertThat(ColumnRanks.of(List.<Row>of(), List.of(ColumnRanks.byName(Row::name)))).isEmpty();
	}

	@Test
	@DisplayName("a plain comparator works alongside the two helpers")
	void acceptsAnyComparator() {
		List<Row> rows = List.of(new Row("B", 2), new Row("A", 1));

		List<String> styles = ColumnRanks.of(rows,
				List.of(Comparator.comparingInt(row -> row.figure())));

		assertThat(styles).containsExactly("--c0:2;", "--c0:1;");
	}
}
