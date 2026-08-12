package capital.scalable.agent.usage;

import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongBiFunction;

/**
 * Counts outbound calls, and never gets in their way.
 *
 * <p>Three kinds, each recorded at its single chokepoint: {@code CLI} where the broker is invoked,
 * {@code API} where a model is called, {@code HTTP} for everything else that leaves the machine.
 * Counting at the chokepoint is what keeps the tally honest — a new caller cannot forget itself.
 *
 * <p>Recording is best effort and <b>never throws</b>. Telemetry that can fail a real call is
 * worse than no telemetry: it turns a full disk into a missed alert.
 */
public class UsageRecorder {

	/** What kind of outbound call was made. */
	public enum Kind {
		CLI,
		API,
		HTTP
	}

	private final Clock clock;

	private final Consumer<Event> sink;

	private final Map<String, LongAdder> counts = new ConcurrentHashMap<>();

	private final Map<String, DoubleAdder> figures = new ConcurrentHashMap<>();

	/**
	 * @param sink where events are durably written; exceptions from it are swallowed
	 */
	public UsageRecorder(Clock clock, Consumer<Event> sink) {
		this.clock = clock;
		this.sink = sink;
	}

	public static UsageRecorder inMemory(Clock clock) {
		return new UsageRecorder(clock, event -> {
		});
	}

	/** The figures a model call carries beyond the fact that it happened. */
	public static final String TOKENS_IN = "tokensIn";

	public static final String TOKENS_OUT = "tokensOut";

	public static final String CACHE_READ_TOKENS = "cacheReadTokens";

	public static final String CACHE_WRITE_TOKENS = "cacheWriteTokens";

	public static final String COST_USD = "costUsd";

	/** The summable figures, in the order a tally reports them. */
	public static final List<String> FIGURES = List.of(TOKENS_IN, TOKENS_OUT, CACHE_READ_TOKENS,
			CACHE_WRITE_TOKENS, COST_USD);

	/**
	 * @param feature the subcommand or tool being served, so a tally can be attributed
	 * @param figures what the call cost beyond happening — tokens and dollars for a model call,
	 *     empty for everything else. A call is still counted when the backend cannot say, so an
	 *     unpriced answer reads as a call with no figures rather than as no call.
	 */
	public record Event(LocalDate day, Kind kind, String command, String feature,
			Map<String, Number> figures) {

		public Event {
			figures = figures == null ? Map.of() : Map.copyOf(figures);
		}

		public Event(LocalDate day, Kind kind, String command, String feature) {
			this(day, kind, command, feature, Map.of());
		}
	}

	/**
	 * A day's model spend.
	 *
	 * <p>Separate from the call counts because it answers a different question: how many times the
	 * agent called out, versus what those calls consumed. Only {@code API} calls carry any of it.
	 */
	public record Spend(long tokensIn, long tokensOut, long cacheReadTokens, long cacheWriteTokens,
			double costUsd) {

		public static final Spend NONE = new Spend(0, 0, 0, 0, 0d);

		public boolean isEmpty() {
			return this.tokensIn == 0 && this.tokensOut == 0 && this.cacheReadTokens == 0
					&& this.cacheWriteTokens == 0 && this.costUsd == 0d;
		}
	}

	/**
	 * Every day held, summed.
	 *
	 * <p>Bounded by the retention window on {@code usage_events}, not by when the agent started —
	 * which is why the span is reported rather than assumed. Null days mean nothing is recorded at
	 * all, and are distinct from a span of one day.
	 */
	public record Totals(LocalDate firstDay, LocalDate lastDay, long cliCalls, long apiCalls,
			long httpCalls, Spend spend) {

		public static final Totals NONE = new Totals(null, null, 0, 0, 0, Spend.NONE);

		public long total() {
			return this.cliCalls + this.apiCalls + this.httpCalls;
		}

		public boolean isEmpty() {
			return total() == 0 && this.spend.isEmpty();
		}
	}

	public void record(Kind kind, String command, String feature) {
		record(kind, command, feature, Map.of());
	}

	public void record(Kind kind, String command, String feature, Map<String, Number> figures) {
		try {
			Event event = new Event(LocalDate.now(this.clock), kind, command,
					feature == null ? "" : feature, figures);
			this.counts.computeIfAbsent(keyOf(event), key -> new LongAdder()).increment();
			event.figures().forEach((name, value) -> this.figures
					.computeIfAbsent(event.day() + "|" + name, key -> new DoubleAdder())
					.add(value.doubleValue()));
			this.sink.accept(event);
		}
		catch (RuntimeException ex) {
			// Deliberately swallowed. A telemetry failure must never surface as a failed broker
			// call, and there is nowhere useful to report it from here.
		}
	}

	/**
	 * Counts for a day, including runs before this one when a durable log is attached.
	 *
	 * <p>Without the durable source the number silently means "since the last restart", which
	 * reads as a quiet day rather than as a lost count.
	 */
	public long countFor(LocalDate day, Kind kind) {
		long durable = this.history.applyAsLong(day, kind);
		if (durable > 0) {
			return durable;
		}
		LongAdder adder = this.counts.get(day + "|" + kind);
		return adder == null ? 0L : adder.sum();
	}

	/**
	 * What the day's model calls consumed, including runs before this one.
	 *
	 * <p>Same precedence as {@link #countFor}: a durable tally wins, because it is the only one
	 * that spans restarts. Reporting the in-memory figure beside a durable count would understate
	 * spend while the count looked right, which is worse than either being absent.
	 */
	public Spend spendFor(LocalDate day) {
		Spend durable = this.spendHistory.apply(day);
		if (durable != null && !durable.isEmpty()) {
			return durable;
		}
		return new Spend(figure(day, TOKENS_IN), figure(day, TOKENS_OUT),
				figure(day, CACHE_READ_TOKENS), figure(day, CACHE_WRITE_TOKENS),
				exactly(day, COST_USD));
	}

	private long figure(LocalDate day, String name) {
		return Math.round(exactly(day, name));
	}

	private double exactly(LocalDate day, String name) {
		DoubleAdder adder = this.figures.get(day + "|" + name);
		return adder == null ? 0d : adder.sum();
	}

	/** Where earlier runs are read from; the default knows nothing before this process. */
	private ToLongBiFunction<LocalDate, Kind> history = (day, kind) -> 0L;

	private Function<LocalDate, Spend> spendHistory = day -> Spend.NONE;

	public void readHistoryFrom(ToLongBiFunction<LocalDate, Kind> history) {
		this.history = history;
	}

	public void readSpendFrom(Function<LocalDate, Spend> spendHistory) {
		this.spendHistory = spendHistory;
	}

	private Supplier<Totals> allTime = () -> Totals.NONE;

	public void readTotalsFrom(Supplier<Totals> allTime) {
		this.allTime = allTime;
	}

	/**
	 * Same precedence as {@link #countFor}: a durable tally wins, being the only one that spans
	 * restarts.
	 */
	public Totals totals() {
		Totals durable = this.allTime.get();
		return durable == null || durable.isEmpty() ? inMemoryTotals() : durable;
	}

	/**
	 * What this process alone has seen, keyed out of the counters it already keeps.
	 *
	 * <p>Reported as "since the last restart" by way of its own span rather than being labelled as
	 * such — a first day of today on a database-less run is the honest answer.
	 */
	private Totals inMemoryTotals() {
		Map<Kind, Long> perKind = new EnumMap<>(Kind.class);
		LocalDate first = null;
		LocalDate last = null;
		for (Map.Entry<String, LongAdder> entry : this.counts.entrySet()) {
			String[] parts = entry.getKey().split("\\|");
			LocalDate day = LocalDate.parse(parts[0]);
			perKind.merge(Kind.valueOf(parts[1]), entry.getValue().sum(), Long::sum);
			first = first == null || day.isBefore(first) ? day : first;
			last = last == null || day.isAfter(last) ? day : last;
		}
		return new Totals(first, last,
				perKind.getOrDefault(Kind.CLI, 0L), perKind.getOrDefault(Kind.API, 0L),
				perKind.getOrDefault(Kind.HTTP, 0L),
				new Spend(Math.round(acrossDays(TOKENS_IN)), Math.round(acrossDays(TOKENS_OUT)),
						Math.round(acrossDays(CACHE_READ_TOKENS)),
						Math.round(acrossDays(CACHE_WRITE_TOKENS)), acrossDays(COST_USD)));
	}

	private double acrossDays(String name) {
		return this.figures.entrySet().stream()
				.filter(entry -> entry.getKey().endsWith("|" + name))
				.mapToDouble(entry -> entry.getValue().sum())
				.sum();
	}

	public long totalFor(LocalDate day) {
		return List.of(Kind.values()).stream().mapToLong(kind -> countFor(day, kind)).sum();
	}

	private static String keyOf(Event event) {
		return event.day() + "|" + event.kind();
	}
}
