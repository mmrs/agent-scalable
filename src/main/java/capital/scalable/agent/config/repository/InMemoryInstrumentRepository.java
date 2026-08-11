package capital.scalable.agent.config.repository;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import capital.scalable.agent.config.entity.InstrumentEntity;

/**
 * The instrument table in memory, for a run with no database.
 *
 * <p>Held to the same contract as the stored one, including the parts easy to lose there: the insert
 * that refuses to overwrite and the version check that reports a concurrent edit. Applying changes,
 * capping the history and stamping who touched a row all live on {@link InstrumentEntity}, so the two
 * cannot drift on semantics — only on where the bytes go. The timestamps are set by hand here because
 * there is no auditing callback in memory.
 */
public class InMemoryInstrumentRepository implements InstrumentRepository {

	private final Map<String, InstrumentEntity> rows = new ConcurrentHashMap<>();

	private final Clock clock;

	public InMemoryInstrumentRepository(Clock clock) {
		this.clock = clock;
	}

	@Override
	public Optional<InstrumentEntity> find(String isin) {
		return Optional.ofNullable(this.rows.get(isin));
	}

	@Override
	public List<InstrumentEntity> all() {
		return List.copyOf(this.rows.values());
	}

	@Override
	public boolean insertIfAbsent(InstrumentEntity instrument) {
		return this.rows.putIfAbsent(instrument.isin(), stamp(instrument)) == null;
	}

	@Override
	public boolean seed(InstrumentEntity shipped) {
		if (insertIfAbsent(shipped)) {
			return true;
		}
		InstrumentEntity current = this.rows.get(shipped.isin());
		if (Objects.isNull(current)) {
			return false;
		}
		InstrumentEntity completed = current.completedBy(shipped);
		if (completed == current) {
			return false;
		}
		this.rows.put(shipped.isin(), stamp(completed));
		return true;
	}

	@Override
	public InstrumentEntity apply(String isin, List<InstrumentEntity.Change> changes,
			Long expectedVersion) {
		return this.rows.compute(isin, (key, current) -> {
			if (Objects.nonNull(expectedVersion)) {
				if (Objects.isNull(current)) {
					// The caller read a row that is no longer there; creating a fresh one would report
					// success for a change applied to nothing.
					throw ConcurrentEditException.deleted(isin, expectedVersion);
				}
				if (!expectedVersion.equals(current.version())) {
					throw new ConcurrentEditException(isin, expectedVersion, current.version());
				}
			}
			InstrumentEntity base = Objects.isNull(current)
					? InstrumentEntity.empty(key, by(changes), reason(changes)) : current;
			return stamp(base.with(changes));
		});
	}

	@Override
	public void delete(String isin) {
		this.rows.remove(isin);
	}

	/** What auditing and {@code @Version} do for the stored implementation. */
	private InstrumentEntity stamp(InstrumentEntity row) {
		Instant now = Instant.now(this.clock);
		return new InstrumentEntity(row.isin(), row.name(), row.financeSymbol(), row.muted(),
				row.note(), row.verdictSellProfitPct(), row.verdictBuyDipPct(),
				row.createdAt() == null ? now : row.createdAt(), row.createdBy(),
				row.createdReason(), now, row.updatedBy(),
				row.version() == null ? 0L : row.version() + 1, row.expiresAt(), row.history());
	}

	private static String by(List<InstrumentEntity.Change> changes) {
		return changes.isEmpty() ? "manual" : changes.get(0).by();
	}

	private static String reason(List<InstrumentEntity.Change> changes) {
		return changes.isEmpty() ? null : changes.get(0).reason();
	}
}
