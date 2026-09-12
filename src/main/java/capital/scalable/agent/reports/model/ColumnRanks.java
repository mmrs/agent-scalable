package capital.scalable.agent.reports.model;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Each row's position in each column's ordering, handed to the page as custom properties.
 *
 * <p>Exists because Telegram's viewer strips {@code <script>}: a header that sorts on click sorts
 * nothing there. Given the ranks, CSS can reorder the rows itself — the stylesheet picks which
 * column's rank drives {@code order}.
 *
 * <p>Ranks, not values: {@code order} takes an integer, and a position is the only integer that
 * orders money, counts and names alike without the page parsing a formatted figure back.
 */
final class ColumnRanks {

	private ColumnRanks() {
	}

	/**
	 * One inline style per row, aligned to {@code rows}, declaring {@code --c0} … {@code --cN}.
	 *
	 * <p>The sort is stable and the ranks are distinct, so rows a column cannot separate keep the
	 * order the server put them in rather than an arbitrary one.
	 */
	static <T> List<String> of(List<T> rows, List<Comparator<T>> byColumn) {
		List<StringBuilder> styles = new ArrayList<>();
		for (int row = 0; row < rows.size(); row++) {
			styles.add(new StringBuilder());
		}
		for (int column = 0; column < byColumn.size(); column++) {
			List<Integer> positions = new ArrayList<>();
			for (int row = 0; row < rows.size(); row++) {
				positions.add(row);
			}
			Comparator<T> order = byColumn.get(column);
			positions.sort((left, right) -> order.compare(rows.get(left), rows.get(right)));
			for (int rank = 0; rank < positions.size(); rank++) {
				styles.get(positions.get(rank)).append("--c").append(column).append(':')
						.append(rank + 1).append(';');
			}
		}
		return styles.stream().map(StringBuilder::toString).toList();
	}

	/**
	 * Orders a column of names as a reader reads them, not by code point — "Ölsaat" is not last.
	 *
	 * <p>A collator per call, not a shared one: {@link Collator} is not thread-safe, and two
	 * reports rendering at once would be sharing its state.
	 */
	static <T> Comparator<T> byName(Function<T, String> name) {
		Collator collator = Collator.getInstance(Locale.ROOT);
		return Comparator.comparing(name, collator::compare);
	}

	/**
	 * Orders a column whose figure the broker may never have sent.
	 *
	 * <p>Unknown sorts below every number rather than as zero — the same choice the page's own
	 * comparator makes, where a cell holding no figure reads as {@code -Infinity}. Filed among the
	 * small values it would claim the broker had answered and answered nothing.
	 */
	static <T, V extends Comparable<V>> Comparator<T> byFigure(Function<T, V> figure) {
		return Comparator.comparing(figure, Comparator.nullsFirst(Comparator.naturalOrder()));
	}
}
