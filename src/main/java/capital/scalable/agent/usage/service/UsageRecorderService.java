package capital.scalable.agent.usage.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongBiFunction;

import capital.scalable.agent.usage.model.UsageEvent;
import capital.scalable.agent.usage.model.UsageKind;
import capital.scalable.agent.usage.model.UsageSpend;
import capital.scalable.agent.usage.model.UsageTotals;

/**
 * Counts outbound calls, and never gets in their way.
 *
 * <p>Three kinds, each recorded at its single chokepoint: {@code CLI} where the broker is invoked,
 * {@code API} where a model is called, {@code HTTP} for everything else that leaves the machine.
 * Counting at the chokepoint is what keeps the tally honest — a new caller cannot forget itself.
 *
 * <p>Recording is best effort and <b>never throws</b>. Telemetry that can fail a real call is
 * worse than no telemetry: it turns a full disk into a missed alert.
 *
 * <p>Hand-wired rather than annotated (§7): the durable sink and the three history hooks are set
 * after construction, which is what {@code MongoUsageEventRepository.recorderFor} assembles.
 */
public class UsageRecorderService {

	private final Clock clock;

	private final Consumer<UsageEvent> sink;

	private final Map<String, LongAdder> counts = new ConcurrentHashMap<>();

	private final Map<String, DoubleAdder> figures = new ConcurrentHashMap<>();

	/** Per day, the model calls whose envelope named no price. */
	private final Map<String, LongAdder> unpriced = new ConcurrentHashMap<>();

	/**
	 * @param sink where events are durably written; exceptions from it are swallowed
	 */
	public UsageRecorderService(Clock clock, Consumer<UsageEvent> sink) {
		this.clock = clock;
		this.sink = sink;
	}

	public static UsageRecorderService inMemory(Clock clock) {
		return new UsageRecorderService(clock, event -> {
		});
	}

	/** The figures a model call carries beyond the fact that it happened. */
	public static final String TOKENS_IN = "tokensIn";

	public static final String TOKENS_OUT = "tokensOut";

	public static final String CACHE_READ_TOKENS = "cacheReadTokens";

	public static final String CACHE_WRITE_TOKENS = "cacheWriteTokens";

	public static final String COST_USD = "costUsd";

	/** Reported by some CLIs and not others; summed like the rest, never inferred. */
	public static final String THINKING_TOKENS = "thinkingTokens";

	/** The summable figures, in the order a tally reports them. */
	public static final List<String> FIGURES = List.of(TOKENS_IN, TOKENS_OUT, CACHE_READ_TOKENS,
			CACHE_WRITE_TOKENS, COST_USD, THINKING_TOKENS);

	public void record(UsageKind kind, String command, String feature) {
		record(kind, command, feature, Map.of());
	}

	public void record(UsageKind kind, String command, String feature, Map<String, Number> figures) {
		try {
			UsageEvent event = new UsageEvent(LocalDate.now(this.clock), kind, command,
					Objects.isNull(feature) ? "" : feature, figures);
			this.counts.computeIfAbsent(keyOf(event), key -> new LongAdder()).increment();
			if (kind == UsageKind.API && !figures.containsKey(COST_USD)) {
				this.unpriced.computeIfAbsent(event.day().toString(), key -> new LongAdder())
						.increment();
			}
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
	public long countFor(LocalDate day, UsageKind kind) {
		long durable = this.history.applyAsLong(day, kind);
		if (durable > 0) {
			return durable;
		}
		LongAdder adder = this.counts.get(day + "|" + kind);
		return Objects.isNull(adder) ? 0L : adder.sum();
	}

	/**
	 * What the day's model calls consumed, including runs before this one.
	 *
	 * <p>Same precedence as {@link #countFor}: a durable tally wins, because it is the only one
	 * that spans restarts. Reporting the in-memory figure beside a durable count would understate
	 * spend while the count looked right, which is worse than either being absent.
	 */
	public UsageSpend spendFor(LocalDate day) {
		UsageSpend durable = this.spendHistory.apply(day);
		if (Objects.nonNull(durable) && !durable.isEmpty()) {
			return durable;
		}
		return new UsageSpend(figure(day, TOKENS_IN), figure(day, TOKENS_OUT),
				figure(day, CACHE_READ_TOKENS), figure(day, CACHE_WRITE_TOKENS),
				figure(day, THINKING_TOKENS), exactly(day, COST_USD),
				unpricedOn(day.toString()));
	}

	private long unpricedOn(String day) {
		LongAdder adder = this.unpriced.get(day);
		return Objects.isNull(adder) ? 0L : adder.sum();
	}

	private long figure(LocalDate day, String name) {
		return Math.round(exactly(day, name));
	}

	private double exactly(LocalDate day, String name) {
		DoubleAdder adder = this.figures.get(day + "|" + name);
		return Objects.isNull(adder) ? 0d : adder.sum();
	}

	/** Where earlier runs are read from; the default knows nothing before this process. */
	private ToLongBiFunction<LocalDate, UsageKind> history = (day, kind) -> 0L;

	private Function<LocalDate, UsageSpend> spendHistory = day -> UsageSpend.NONE;

	public void readHistoryFrom(ToLongBiFunction<LocalDate, UsageKind> history) {
		this.history = history;
	}

	public void readSpendFrom(Function<LocalDate, UsageSpend> spendHistory) {
		this.spendHistory = spendHistory;
	}

	private Supplier<UsageTotals> allTime = () -> UsageTotals.NONE;

	public void readTotalsFrom(Supplier<UsageTotals> allTime) {
		this.allTime = allTime;
	}

	/**
	 * Same precedence as {@link #countFor}: a durable tally wins, being the only one that spans
	 * restarts.
	 */
	public UsageTotals totals() {
		UsageTotals durable = this.allTime.get();
		return Objects.isNull(durable) || durable.isEmpty() ? inMemoryTotals() : durable;
	}

	/**
	 * What this process alone has seen, keyed out of the counters it already keeps.
	 *
	 * <p>Reported as "since the last restart" by way of its own span rather than being labelled as
	 * such — a first day of today on a database-less run is the honest answer.
	 */
	private UsageTotals inMemoryTotals() {
		Map<UsageKind, Long> perKind = new EnumMap<>(UsageKind.class);
		LocalDate first = null;
		LocalDate last = null;
		for (Map.Entry<String, LongAdder> entry : this.counts.entrySet()) {
			String[] parts = entry.getKey().split("\\|");
			LocalDate day = LocalDate.parse(parts[0]);
			perKind.merge(UsageKind.valueOf(parts[1]), entry.getValue().sum(), Long::sum);
			first = Objects.isNull(first) || day.isBefore(first) ? day : first;
			last = Objects.isNull(last) || day.isAfter(last) ? day : last;
		}
		return new UsageTotals(first, last,
				perKind.getOrDefault(UsageKind.CLI, 0L), perKind.getOrDefault(UsageKind.API, 0L),
				perKind.getOrDefault(UsageKind.HTTP, 0L),
				new UsageSpend(Math.round(acrossDays(TOKENS_IN)), Math.round(acrossDays(TOKENS_OUT)),
						Math.round(acrossDays(CACHE_READ_TOKENS)),
						Math.round(acrossDays(CACHE_WRITE_TOKENS)),
						Math.round(acrossDays(THINKING_TOKENS)), acrossDays(COST_USD),
						this.unpriced.values().stream().mapToLong(LongAdder::sum).sum()));
	}

	private double acrossDays(String name) {
		return this.figures.entrySet().stream()
				.filter(entry -> entry.getKey().endsWith("|" + name))
				.mapToDouble(entry -> entry.getValue().sum())
				.sum();
	}

	public long totalFor(LocalDate day) {
		return List.of(UsageKind.values()).stream().mapToLong(kind -> countFor(day, kind)).sum();
	}

	private static String keyOf(UsageEvent event) {
		return event.day() + "|" + event.kind();
	}
}
