package capital.scalable.agent.config.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.InstrumentSettings;
import capital.scalable.agent.config.SymbolResolver;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * The instrument table as the engine sees it, held in memory and refreshed on a TTL.
 *
 * <p>Two properties matter more than the lookup itself.
 *
 * <p><b>The swap is atomic.</b> A monitor cycle reads this while a change may be arriving; it gets the
 * table as it was before or as it is after, never a half-applied edit in which one holding is muted and
 * its threshold is not.
 *
 * <p><b>A failure keeps the last good table.</b> An unreadable store leaves the previous read in place
 * and says so, rather than serving an empty table — which would un-mute everything the moment the
 * database wobbled, and look exactly like alerts working again.
 */
@Slf4j
@Service
public class InstrumentTableService implements InstrumentSettings {

	private final InstrumentRepository instruments;

	private final Clock clock;

	private final Duration ttl;

	private final AtomicReference<Map<String, AgentProperties.InstrumentProperties>> table =
			new AtomicReference<>(Map.of());

	/**
	 * Every ISIN the store holds a row for, expired ones included.
	 *
	 * <p>Separate from the table because {@link #observe} must not keep re-inserting a row it cannot
	 * see: an expired row is filtered out of the table, so membership there would read as "unknown"
	 * and attempt an insert every cycle, forever.
	 */
	private final AtomicReference<Set<String>> stored = new AtomicReference<>(Set.of());

	/** Rows stored without a name, so a read that carries one can fill it in. */
	private final AtomicReference<Set<String>> nameless = new AtomicReference<>(Set.of());

	private volatile Instant refreshedAt = Instant.EPOCH;

	/** Optional: fills the market-data symbol for a newly discovered name. Null until wired. */
	private volatile SymbolResolver resolver;

	public InstrumentTableService(InstrumentRepository instruments, Clock clock,
			@Value("${agent.instrument-table.refresh}") Duration ttl) {
		this.instruments = instruments;
		this.clock = clock;
		this.ttl = ttl;
		refresh();
	}

	/**
	 * Wire an ISIN-to-symbol lookup for discovery. Optional, and a method rather than a
	 * constructor parameter, so the table keeps working with no market data configured.
	 */
	public void resolveSymbolsWith(SymbolResolver resolver) {
		this.resolver = resolver;
		log.info("Discovery resolves market-data symbols by ISIN lookup.");
	}

	/** Never null: an instrument nobody has configured still has defaults. */
	@Override
	public AgentProperties.InstrumentProperties forIsin(String isin) {
		// An empty table is always stale. On a fresh database the seeding migration may not have run
		// when this bean was built, and waiting out the TTL would mean a window with no mutes in force
		// and no symbols — self-healing on the next lookup instead.
		if (this.table.get().isEmpty()
				|| Duration.between(this.refreshedAt, Instant.now(this.clock)).compareTo(this.ttl) >= 0) {
			refresh();
		}
		AgentProperties.InstrumentProperties found = this.table.get().get(key(isin));
		return Objects.isNull(found) ? AgentProperties.InstrumentProperties.none(isin) : found;
	}

	/**
	 * Record an ISIN the table does not cover, once.
	 *
	 * <p>"Covered" is membership of the ISIN set already in memory, so the common case costs one lookup
	 * per name and no database traffic — this runs on every snapshot, once a minute.
	 *
	 * <p>When a {@link SymbolResolver} is wired, the new row arrives with its market-data symbol
	 * already filled — an exact lookup by ISIN, not the name-guessing {@code discovered} refuses.
	 * The resolution is recorded in the row's history like any other change.
	 *
	 * <p>A failure is logged and swallowed. Discovery is bookkeeping; letting it propagate would cost
	 * the snapshot its verdicts, and a monitor that stops judging positions because it could not write
	 * a note is much the worse failure.
	 */
	@Override
	public void observe(Map<String, String> namesByIsin) {
		if (CollectionUtils.isEmpty(namesByIsin)) {
			return;
		}
		nameNameless(namesByIsin);

		Set<String> known = this.stored.get();
		Set<String> seen = new HashSet<>();
		List<String> unknown = new ArrayList<>();
		for (String isin : namesByIsin.keySet()) {
			// Both membership tests use the same case-insensitive key. Deduplicating on the raw
			// string while checking the store on the key let one name arrive twice in a snapshot
			// under two casings — which the table treats as one instrument and the insert as two.
			if (StringUtils.hasText(isin) && !known.contains(key(isin)) && seen.add(key(isin))) {
				unknown.add(isin);
			}
		}
		if (unknown.isEmpty()) {
			return;
		}

		try {
			List<String> resolved = new ArrayList<>();
			List<String> unresolved = new ArrayList<>();
			for (String isin : unknown) {
				InstrumentEntity row = InstrumentEntity.discovered(isin, namesByIsin.get(isin));
				String symbol = resolve(isin);
				if (Objects.nonNull(symbol)) {
					row = row.with(List.of(new InstrumentEntity.Change(Instant.now(this.clock),
							"discovery", "resolved by market-data ISIN lookup",
							InstrumentEntity.Field.FINANCE_SYMBOL.key(), null, symbol)));
				}
				if (!this.instruments.insertIfAbsent(row)) {
					continue;
				}
				if (Objects.nonNull(symbol)) {
					resolved.add(isin + " as " + symbol);
				}
				else {
					unresolved.add(isin);
				}
			}
			if (!resolved.isEmpty()) {
				log.info("Instruments on the account recorded with a symbol from the ISIN "
						+ "lookup: {}", resolved);
			}
			if (!unresolved.isEmpty()) {
				// Said out loud: these are names on the account with no market-data symbol, so
				// earnings and news skip them until one is set.
				log.info("Instruments on the account with no table entry, recorded with no "
						+ "market-data symbol: {}", unresolved);
			}
			if (!resolved.isEmpty() || !unresolved.isEmpty()) {
				refresh();
			}
		}
		catch (RuntimeException ex) {
			log.warn("could not record newly seen instruments {}: {}", unknown, ex.toString());
		}
	}

	/**
	 * Give a name to stored rows that have none, from the names this read carries.
	 *
	 * <p>Rows discovered before discovery kept the broker's name were stored with none, and the trigger
	 * for discovery is "never seen", so nothing else would ever revisit them. Only an empty name is
	 * filled: a name already stored, whoever set it, is left as it is.
	 */
	private void nameNameless(Map<String, String> namesByIsin) {
		Set<String> missing = this.nameless.get();
		if (missing.isEmpty()) {
			return;
		}
		try {
			List<String> named = new ArrayList<>();
			for (Map.Entry<String, String> entry : namesByIsin.entrySet()) {
				if (StringUtils.hasText(entry.getKey()) && StringUtils.hasText(entry.getValue())
						&& missing.contains(key(entry.getKey()))
						&& this.instruments.seed(InstrumentEntity.discovered(entry.getKey(), entry.getValue()))) {
					named.add(entry.getKey() + " as " + entry.getValue().strip());
				}
			}
			if (!named.isEmpty()) {
				log.info("Named instruments stored without one, from the account read: {}", named);
				refresh();
			}
		}
		catch (RuntimeException ex) {
			log.warn("could not name instruments stored without one: {}", ex.toString());
		}
	}

	/**
	 * Resolve stored rows that have no market-data symbol, once.
	 *
	 * <p>Exists for names discovered before a resolver was wired, which the discovery path will
	 * never revisit — its trigger is "never seen", and these have been seen. A name the provider
	 * cannot resolve stays unmapped and is only retried on the next start.
	 *
	 * <p>Callers run this off the startup path: lookups are paced and the provider may be slow,
	 * and boot must not wait on either.
	 */
	public void backfillSymbols() {
		if (Objects.isNull(this.resolver)) {
			return;
		}
		try {
			int filled = 0;
			for (InstrumentEntity row : this.instruments.all()) {
				if (StringUtils.hasText(row.financeSymbol())) {
					continue;
				}
				String symbol = resolve(row.isin());
				if (Objects.isNull(symbol)) {
					continue;
				}
				this.instruments.apply(row.isin(), List.of(new InstrumentEntity.Change(
						Instant.now(this.clock), "discovery", "resolved by market-data ISIN lookup",
						InstrumentEntity.Field.FINANCE_SYMBOL.key(), null, symbol)),
						row.version());
				filled++;
			}
			if (filled > 0) {
				log.info("Filled the market-data symbol of {} instrument(s) from the ISIN lookup.",
						filled);
				refresh();
			}
		}
		catch (RuntimeException ex) {
			log.warn("symbol backfill stopped early: {}", ex.toString());
		}
	}

	/**
	 * Null when no resolver is wired, the lookup knows nothing, or it fails. A failure costs the
	 * row its symbol, never the row: discovery is bookkeeping, and each name is tried only on the
	 * cycle that first sees it, so a lookup outage is not retried forever.
	 */
	private String resolve(String isin) {
		SymbolResolver lookup = this.resolver;
		if (Objects.isNull(lookup)) {
			return null;
		}
		try {
			return lookup.resolve(isin).filter(StringUtils::hasText).orElse(null);
		}
		catch (RuntimeException ex) {
			log.warn("symbol lookup for {} failed, recording it without one: {}", isin,
					ex.toString());
			return null;
		}
	}

	/** Re-read and swap. Called on the TTL, and directly by a write that wants to be visible now. */
	public final void refresh() {
		Map<String, AgentProperties.InstrumentProperties> next = new HashMap<>();
		Set<String> present = new HashSet<>();
		Set<String> unnamed = new HashSet<>();
		Instant now = Instant.now(this.clock);
		try {
			for (InstrumentEntity row : this.instruments.all()) {
				present.add(key(row.isin()));
				if (!StringUtils.hasText(row.name())) {
					unnamed.add(key(row.isin()));
				}
				// An expired row is ignored rather than applied, and deliberately not deleted: the
				// history is the record of why the mute existed, and outlives the mute.
				if (row.isActive(now)) {
					next.put(key(row.isin()), propertiesOf(row));
				}
			}
		}
		catch (RuntimeException ex) {
			// Named, not swallowed. A silent fallback is indistinguishable from a store that is
			// simply empty, and the two call for opposite responses.
			log.warn("instrument table unreadable, keeping the previous one ({} entries): {}",
					this.table.get().size(), ex.toString());
			this.refreshedAt = now;
			return;
		}
		this.table.set(Map.copyOf(next));
		this.stored.set(Set.copyOf(present));
		this.nameless.set(Set.copyOf(unnamed));
		this.refreshedAt = now;
	}

	/** How many instruments the table currently serves. Zero is worth noticing, hence public. */
	public int size() {
		return this.table.get().size();
	}

	private static AgentProperties.InstrumentProperties propertiesOf(InstrumentEntity row) {
		return new AgentProperties.InstrumentProperties(row.isin(), row.name(), row.financeSymbol(),
				row.muted(), row.note(), row.verdictSellProfitPct(), row.verdictBuyDipPct(),
				row.reportsEarnings());
	}

	/**
	 * Keys compare without case, as the tracked lookup always did — the broker and the table disagree
	 * on case for some ISINs, and a case-sensitive map would serve defaults for a name that is muted.
	 */
	private static String key(String isin) {
		return StringUtils.hasText(isin) ? isin.strip().toUpperCase(Locale.ROOT) : "";
	}
}
