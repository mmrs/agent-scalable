package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * One report as data: its blocks in reading order, every figure already worked out and rounded here.
 * The console's app draws it and computes nothing, so the page cannot disagree with the engine.
 *
 * @param pageSize how many rows a long table opens on
 */
public record ReportDocument(String title, String dateline, List<Block> blocks, int pageSize, String foot) {

	public ReportDocument {
		blocks = List.copyOf(blocks);
	}

	/** One part of a report; {@code kind} in the JSON names which. */
	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
	@JsonSubTypes({
			@JsonSubTypes.Type(value = Hero.class, name = "hero"),
			@JsonSubTypes.Type(value = Stats.class, name = "stats"),
			@JsonSubTypes.Type(value = Note.class, name = "note"),
			@JsonSubTypes.Type(value = Heading.class, name = "heading"),
			@JsonSubTypes.Type(value = Table.class, name = "table"),
			@JsonSubTypes.Type(value = Series.class, name = "series"),
			@JsonSubTypes.Type(value = Cards.class, name = "cards"),
			@JsonSubTypes.Type(value = Shares.class, name = "shares"),
			@JsonSubTypes.Type(value = Signals.class, name = "signals"),
			@JsonSubTypes.Type(value = Cycles.class, name = "cycles") })
	public sealed interface Block {
	}

	/** Text in a tone: {@code up}, {@code down}, {@code muted} or none. */
	public record Line(String text, String tone) {
	}

	/** The one figure a report is about. */
	public record Hero(String label, String value, String tone, List<Line> lines) implements Block {
	}

	public record Stats(List<Stat> stats) implements Block {
	}

	/** @param value null where there is nothing to state; the first line then says why */
	public record Stat(String label, String value, String tone, List<Line> lines) {
	}

	/**
	 * @param warn something the reader must not miss, as a total that leaves something out
	 * @param summary set when the text is folded away under it
	 */
	public record Note(String text, boolean warn, String summary, List<String> items) implements Block {

		static Note of(String text) {
			return new Note(text, false, null, List.of());
		}

		static Note warning(String text) {
			return new Note(text, true, null, List.of());
		}
	}

	public record Heading(String text, String side) implements Block {
	}

	/**
	 * @param summary set when the table is folded away under it, {@code isin} and {@code side} beside it
	 * @param subs the name of the switch that shows each cell's second line; null shows them always
	 * @param sort the column the rows arrive ordered by, or -1 for an order of their own
	 * @param empty what an empty table says
	 */
	public record Table(String summary, String isin, String side, List<Column> columns, List<Row> rows,
			int sort, boolean descending, String subs, String empty) implements Block {

		/** A plain table, its rows ordered by one column. */
		static Table of(List<Column> columns, List<Row> rows, int sort, boolean descending, String empty) {
			return new Table(null, null, null, columns, rows, sort, descending, null, empty);
		}

		Table folded(String summary, String isin, String side) {
			return new Table(summary, isin, side, this.columns, this.rows, this.sort, this.descending,
					this.subs, this.empty);
		}
	}

	/** @param optional a reader may hide it; {@code shown} is how it starts */
	public record Column(String label, boolean text, boolean optional, boolean shown) {

		static Column text(String label) {
			return new Column(label, true, false, true);
		}

		static Column figure(String label) {
			return new Column(label, false, false, true);
		}
	}

	/** @param isin set where the row is an instrument, for its logo and its page */
	public record Row(List<Cell> cells, String isin, boolean strong) {

		static Row of(Cell... cells) {
			return new Row(List.of(cells), null, false);
		}

		static Row of(String isin, Cell... cells) {
			return new Row(List.of(cells), isin, false);
		}
	}

	/**
	 * @param sub a second, quieter line
	 * @param order what a numeric column sorts by; null sorts last, as a figure nobody stated
	 * @param hint said on hover
	 */
	public record Cell(String text, String tone, String sub, BigDecimal order, String hint) {

		static Cell text(String text) {
			return new Cell(text, null, null, null, null);
		}

		static Cell figure(String text, BigDecimal order) {
			return new Cell(text, null, null, order, null);
		}

		static Cell toned(String text, BigDecimal order) {
			return new Cell(text, order.signum() >= 0 ? "up" : "down", null, order, null);
		}

		Cell under(String sub) {
			return new Cell(this.text, this.tone, sub, this.order, this.hint);
		}
	}

	/**
	 * Figures per period, drawn on one time axis and listed beneath.
	 *
	 * @param columns what each period's values are, in order
	 * @param grains the groupings offered, one of them {@code initial}
	 * @param listed whether the periods are also a table
	 */
	public record Series(String title, String sign, List<Measure> columns, List<Panel> panels,
			List<Grain> grains, String initial, boolean listed) implements Block {
	}

	/** @param count a whole number rather than money */
	public record Measure(String label, boolean count) {
	}

	/** One value axis. {@code fit} leaves zero out of view, for levels it would flatten. */
	public record Panel(String title, boolean fit, List<Plot> plots) {
	}

	/** @param style {@code line}, {@code dash} or {@code bar}; {@code sign} colours a bar by its own sign */
	public record Plot(int column, String style, String colour, String label) {
	}

	/** Periods oldest first; keys sort as text within one grouping. */
	public record Grain(String key, String label, String heading, List<Period> periods) {
	}

	/**
	 * @param label shown instead of the key where the two differ
	 * @param values one per measure, null where it is not known
	 * @param also the same measures on another basis, named by the report, or null
	 * @param soft rebuilt rather than stated by the broker
	 */
	public record Period(String key, String label, List<BigDecimal> values, List<BigDecimal> also,
			boolean soft) {
	}

	public record Cards(List<Card> cards) implements Block {
	}

	public record Card(String isin, String title, String value, String change, String tone, String text,
			List<Link> links) {
	}

	/**
	 * @param href a web link, or null
	 * @param sentiment what the news it opens means, or null
	 */
	public record Link(String text, String href, Sentiment sentiment) {
	}

	public record Sentiment(String text, String tone) {
	}

	/** A whole in parts, largest first. */
	public record Shares(List<Share> shares) implements Block {
	}

	public record Share(String name, String value, BigDecimal percent) {
	}

	public record Signals(List<Group> groups) implements Block {
	}

	public record Group(String action, String text, List<Signal> signals) {
	}

	public record Signal(String isin, String name, String prices, String rule, String percent, String tone) {
	}

	public record Cycles(List<Cycle> cycles) implements Block {
	}

	public record Cycle(String at, String meta, List<Entry> entries) {
	}

	public record Entry(String kind, String tone, String name, String text) {
	}
}
