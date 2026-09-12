package capital.scalable.agent.reports.model;

import java.util.List;

/**
 * A table the page can re-sort with no script, and the order it opens on.
 *
 * <p>Shared by both reports rather than written per report: the rules are fiddly, the two pages
 * have to agree on the shape of an id, and a second copy of this drifts from the first.
 *
 * @param id distinguishes one table's radios and rules from another's, and must be unique
 *     across the page — two tables sharing an id share a radio group, and sorting one silently
 *     reorders the other
 * @param columns how many columns carry a rank, which is every column the page offers
 */
public record SortableTable(String id, int columns, int openOn, boolean openDescending) {

	/**
	 * The rules that let a reader re-sort these tables without any script.
	 *
	 * <p>Each row carries its rank per column, so CSS only has to choose which rank drives
	 * {@code order}. Descending is the ascending rank negated rather than a second set of ranks.
	 *
	 * <p>Held back from browsers that run script, which still sort by moving the rows themselves —
	 * and guarded by {@code @supports} in the stylesheet, so an engine without
	 * {@code display:contents} keeps a plain table in the order the server chose.
	 *
	 * <p>Attribute values are unquoted on purpose. A {@code <style>} element is raw text, so an
	 * escaped quote would arrive as {@code &quot;} and break the selector — and every id here is
	 * machine-made, so it is a valid identifier by construction.
	 */
	public static String rules(List<SortableTable> tables) {
		StringBuilder css = new StringBuilder();
		for (SortableTable table : tables) {
			css.append("html:not(.js) #").append(table.id()).append("-grid{grid-template-columns:")
					.append("repeat(").append(table.columns()).append(",auto)}\n");
			for (int column = 0; column < table.columns(); column++) {
				String base = "html:not(.js) #srt-" + table.id() + "-" + column;
				css.append(base).append("-asc:checked~.scroll td{order:var(--c").append(column)
						.append(")}\n");
				css.append(base).append("-desc:checked~.scroll td{order:calc(0 - var(--c")
						.append(column).append("))}\n");
				// The chosen arrow is lit, so the table says how it is ordered rather than
				// leaving the reader to infer it from the rows.
				css.append(base).append("-asc:checked~.scroll label[for=srt-").append(table.id())
						.append('-').append(column).append("-asc],\n");
				css.append(base).append("-desc:checked~.scroll label[for=srt-").append(table.id())
						.append('-').append(column).append("-desc]{color:var(--accent)}\n");
			}
		}
		return css.toString();
	}
}
