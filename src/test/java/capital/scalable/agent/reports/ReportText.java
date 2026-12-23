package capital.scalable.agent.reports;

import java.util.List;
import java.util.Objects;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.ReportDocument.Series;
import capital.scalable.agent.reports.model.ReportDocument.Table;

/** A document as a reader meets it: one line of text for each thing it says, in order. */
public final class ReportText {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private ReportText() {
	}

	public static String of(ReportDocument document) {
		StringBuilder out = new StringBuilder();
		append(out, MAPPER.valueToTree(document));
		return out.toString();
	}

	/** The table whose first heading and first column are these, so a test can read a cell by name. */
	public static Table table(ReportDocument document, String firstColumn) {
		return document.blocks().stream().filter(Table.class::isInstance).map(Table.class::cast)
				.filter(table -> table.columns().getFirst().label().equals(firstColumn)).findFirst().orElseThrow();
	}

	public static Series series(ReportDocument document, String title) {
		return document.blocks().stream().filter(Series.class::isInstance).map(Series.class::cast)
				.filter(series -> series.title().equals(title)).findFirst().orElseThrow();
	}

	/** One period's figures, in the order of the series' columns. */
	public static List<String> period(ReportDocument document, String title, String grain, String key) {
		return series(document, title).grains().stream().filter(one -> one.key().equals(grain))
				.flatMap(one -> one.periods().stream()).filter(period -> period.key().equals(key))
				.flatMap(period -> period.values().stream())
				.map(value -> Objects.isNull(value) ? "—" : value.toPlainString()).toList();
	}

	private static void append(StringBuilder out, JsonNode node) {
		if (node.isString() || node.isNumber()) {
			out.append(node.asString()).append('\n');
		}
		else {
			node.forEach(child -> append(out, child));
		}
	}
}
