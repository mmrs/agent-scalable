package capital.scalable.agent.config.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InMemoryInstrumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The table the engine reads.
 *
 * <p>The case worth pinning hardest is the failing one. A store that cannot be read must leave the
 * previous table in place: serving an empty one would un-mute every muted name the moment the database
 * wobbled, and an alert arriving for something the user silenced reads as the mute never having worked.
 */
class InstrumentTableServiceTest {

	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-11T09:00:00Z"), ZoneOffset.UTC);

	private static final Duration TTL = Duration.ofMinutes(1);

	private static InstrumentEntity row(String isin, String symbol, Boolean muted,
			Instant expiresAt) {
		return new InstrumentEntity(isin, "Base Name", symbol, muted, "note", null, null, null,
				"seed", "shipped", null, "seed", 1L, expiresAt, List.of());
	}

	private static InstrumentRepository storeWith(InstrumentEntity... rows) {
		InstrumentRepository store = new InMemoryInstrumentRepository(CLOCK);
		for (InstrumentEntity row : rows) {
			store.insertIfAbsent(row);
		}
		return store;
	}

	@Test
	@DisplayName("a stored row is served field for field")
	void servesStoredRows() {
		InstrumentTableService table =
				new InstrumentTableService(storeWith(row("US1", "AAPL", true, null)), CLOCK, TTL);

		assertThat(table.forIsin("US1").isMuted()).isTrue();
		assertThat(table.forIsin("US1").financeSymbol()).isEqualTo("AAPL");
		assertThat(table.forIsin("US1").name()).isEqualTo("Base Name");
		assertThat(table.forIsin("US1").note()).isEqualTo("note");
	}

	@Test
	@DisplayName("an unknown instrument gets defaults rather than null")
	void unknownIsEmptyNotNull() {
		InstrumentTableService table =
				new InstrumentTableService(storeWith(), CLOCK, TTL);

		assertThat(table.forIsin("US-NOBODY")).isNotNull();
		assertThat(table.forIsin("US-NOBODY").isMuted()).isFalse();
		assertThat(table.forIsin("US-NOBODY").symbolOr("FALLBACK")).isEqualTo("FALLBACK");
	}

	@Test
	@DisplayName("lookup ignores case, as the tracked table always did")
	void lookupIgnoresCase() {
		InstrumentTableService table =
				new InstrumentTableService(storeWith(row("US02079K3059", "GOOGL", null, null)),
						CLOCK, TTL);

		assertThat(table.forIsin("us02079k3059").financeSymbol()).isEqualTo("GOOGL");
	}

	@Test
	@DisplayName("an expired row stops applying without being deleted")
	void expiredRowIsIgnored() {
		InstrumentRepository store =
				storeWith(row("US3", "TEL", true, Instant.parse("2026-08-01T00:00:00Z")));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);

		assertThat(table.forIsin("US3").isMuted()).isFalse();
		assertThat(store.find("US3")).as("the row survives, so its history does").isPresent();
	}

	@Test
	@DisplayName("an unreadable store keeps the last good table rather than dropping the mutes")
	void failureKeepsLastGood() {
		FailableStore store = new FailableStore();
		store.insertIfAbsent(row("US4", "TEL", true, null));

		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		assertThat(table.forIsin("US4").isMuted()).isTrue();

		store.failing = true;
		table.refresh();

		assertThat(table.forIsin("US4").isMuted())
				.as("a database wobble must not silently un-mute what the user silenced")
				.isTrue();
		assertThat(table.size()).isEqualTo(1);
	}

	@Test
	@DisplayName("an instrument in no table is recorded once, with no symbol guessed for it")
	void discoveryRecordsUnknownNames() {
		InstrumentRepository store = storeWith(row("US1", "AAPL", null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);

		table.observe(List.of("US1", "US7960508882"));

		assertThat(store.find("US7960508882")).get().satisfies(discovered -> {
			assertThat(discovered.financeSymbol())
					.as("RNMBY and RHM.DE are different instruments; a guess returns the wrong company")
					.isNull();
			assertThat(discovered.createdBy()).isEqualTo("discovery");
		});
		assertThat(table.forIsin("US7960508882").symbolOr(null))
				.as("visible immediately, so the next earnings pass reports it as unmapped")
				.isNull();
	}

	@Test
	@DisplayName("with a lookup wired, a discovered name arrives with its symbol filled")
	void discoveryFillsTheSymbolWhenALookupIsWired() {
		InstrumentRepository store = storeWith();
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		table.resolveSymbolsWith(isin -> Optional.of("JNJ"));

		table.observe(List.of("US4781601046"));

		assertThat(store.find("US4781601046")).get().satisfies(discovered -> {
			assertThat(discovered.financeSymbol()).isEqualTo("JNJ");
			assertThat(discovered.history())
					.as("a resolved symbol is a change like any other, so it leaves a record")
					.anySatisfy(change -> {
						assertThat(change.field()).isEqualTo("financeSymbol");
						assertThat(change.to()).isEqualTo("JNJ");
					});
		});
		assertThat(table.forIsin("US4781601046").symbolOr(null))
				.as("visible immediately, so the next earnings pass covers it")
				.isEqualTo("JNJ");
	}

	@Test
	@DisplayName("a failing lookup costs the row its symbol, never the row")
	void aFailingLookupStillRecordsTheRow() {
		InstrumentRepository store = storeWith();
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		table.resolveSymbolsWith(isin -> {
			throw new IllegalStateException("provider down");
		});

		table.observe(List.of("US4781601046"));

		assertThat(store.find("US4781601046")).get().satisfies(discovered ->
				assertThat(discovered.financeSymbol()).isNull());
	}

	@Test
	@DisplayName("a lookup that knows nothing records the name without a symbol")
	void anEmptyLookupRecordsTheRowUnmapped() {
		InstrumentRepository store = storeWith();
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		table.resolveSymbolsWith(isin -> Optional.empty());

		table.observe(List.of("US4781601046"));

		assertThat(store.find("US4781601046")).get().satisfies(discovered ->
				assertThat(discovered.financeSymbol()).isNull());
	}

	@Test
	@DisplayName("the lookup is asked only for names the table has never seen")
	void theLookupIsAskedOnlyForNewNames() {
		// Discovery runs once a minute over every ISIN a snapshot touched; a lookup per known
		// name per cycle would be the whole free-tier quota spent on answers already stored.
		InstrumentRepository store = storeWith(row("US1", "AAPL", null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		AtomicInteger lookups = new AtomicInteger();
		table.resolveSymbolsWith(isin -> {
			lookups.incrementAndGet();
			return Optional.of("JNJ");
		});

		table.observe(List.of("US1", "US4781601046"));
		table.observe(List.of("US1", "US4781601046"));

		assertThat(lookups.get()).isEqualTo(1);
	}

	@Test
	@DisplayName("backfill fills rows discovered before the resolver existed")
	void backfillFillsRowsDiscoveredBeforeTheResolver() {
		// Discovery's trigger is "never seen"; a name recorded symbol-less before the resolver
		// was wired has been seen, so only this pass can ever reach it.
		InstrumentRepository store = storeWith(row("US4781601046", null, null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		table.resolveSymbolsWith(isin -> Optional.of("JNJ"));

		table.backfillSymbols();

		assertThat(store.find("US4781601046")).get().satisfies(filled ->
				assertThat(filled.financeSymbol()).isEqualTo("JNJ"));
		assertThat(table.forIsin("US4781601046").symbolOr(null)).isEqualTo("JNJ");
	}

	@Test
	@DisplayName("backfill never touches a symbol somebody set")
	void backfillLeavesSetSymbolsAlone() {
		InstrumentRepository store = storeWith(row("US1", "AAPL", null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		AtomicInteger lookups = new AtomicInteger();
		table.resolveSymbolsWith(isin -> {
			lookups.incrementAndGet();
			return Optional.of("WRONG");
		});

		table.backfillSymbols();

		assertThat(lookups.get()).isZero();
		assertThat(store.find("US1")).get().satisfies(kept ->
				assertThat(kept.financeSymbol()).isEqualTo("AAPL"));
	}

	@Test
	@DisplayName("backfill without a resolver is a no-op")
	void backfillWithoutResolverIsANoOp() {
		InstrumentRepository store = storeWith(row("US4781601046", null, null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);

		table.backfillSymbols();

		assertThat(store.find("US4781601046")).get().satisfies(untouched ->
				assertThat(untouched.financeSymbol()).isNull());
	}

	@Test
	@DisplayName("a name the provider cannot resolve stays unmapped, and costs the pass nothing")
	void backfillSkipsWhatItCannotResolve() {
		InstrumentRepository store = storeWith(row("US4781601046", null, null, null),
				row("US84615Q1031", null, null, null));
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		table.resolveSymbolsWith(isin ->
				"US4781601046".equals(isin) ? Optional.of("JNJ") : Optional.empty());

		table.backfillSymbols();

		assertThat(store.find("US4781601046")).get().satisfies(filled ->
				assertThat(filled.financeSymbol()).isEqualTo("JNJ"));
		assertThat(store.find("US84615Q1031")).get().satisfies(unresolved ->
				assertThat(unresolved.financeSymbol()).isNull());
	}

	@Test
	@DisplayName("a second sighting writes nothing")
	void discoveryIsIdempotent() {
		CountingStore store = new CountingStore();
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);

		table.observe(List.of("US7960508882"));
		table.observe(List.of("US7960508882"));

		assertThat(store.inserts)
				.as("this runs once a minute; a write per cycle would be a write per cycle forever")
				.isEqualTo(1);
	}

	@Test
	@DisplayName("a store that cannot be written to costs the snapshot nothing")
	void discoveryFailureIsSwallowed() {
		// A monitor that stopped judging positions because it could not write a note would be much
		// the worse failure.
		FailableStore store = new FailableStore();
		InstrumentTableService table = new InstrumentTableService(store, CLOCK, TTL);
		store.failing = true;

		table.observe(List.of("US7960508882"));

		assertThat(table.forIsin("US7960508882")).isNotNull();
	}

	@Test
	@DisplayName("an empty table is re-read on the next lookup, whatever the TTL says")
	void emptyTableIsAlwaysStale() {
		// Proven necessary by running it: the seeding migration applies after this bean is built, so on
		// a fresh database the constructor's read finds nothing. Waiting out the TTL would mean a window
		// with no mutes in force and no symbols. The clock here never moves, so the TTL never expires
		// and only the empty-table check can make this pass.
		InstrumentRepository store = new InMemoryInstrumentRepository(CLOCK);
		InstrumentTableService table =
				new InstrumentTableService(store, CLOCK, Duration.ofDays(1));
		assertThat(table.size()).isZero();

		store.insertIfAbsent(row("US1", "AAPL", null, null));

		assertThat(table.forIsin("US1").financeSymbol()).isEqualTo("AAPL");
		assertThat(table.size()).isEqualTo(1);
	}

	@Test
	@DisplayName("a populated table is not re-read until the window expires")
	void populatedTableRespectsTheWindow() {
		// The other half: without this the check above would be indistinguishable from having no window
		// at all, which would mean a database read per holding per cycle.
		CountingStore store = new CountingStore();
		store.insertIfAbsent(row("US1", "AAPL", null, null));
		InstrumentTableService table =
				new InstrumentTableService(store, CLOCK, Duration.ofDays(1));
		int readsAfterConstruction = store.reads;

		table.forIsin("US1");
		table.forIsin("US1");

		assertThat(store.reads).isEqualTo(readsAfterConstruction);
	}

	/** A store that can be made to fail, standing in for a database that has gone away. */
	private static final class FailableStore implements InstrumentRepository {

		private final InstrumentRepository delegate = new InMemoryInstrumentRepository(CLOCK);

		private boolean failing;

		@Override
		public Optional<InstrumentEntity> find(String isin) {
			return this.delegate.find(isin);
		}

		@Override
		public List<InstrumentEntity> all() {
			if (this.failing) {
				throw new IllegalStateException("no connection");
			}
			return this.delegate.all();
		}

		@Override
		public boolean seed(InstrumentEntity shipped) {
			return this.delegate.seed(shipped);
		}

		@Override
		public boolean insertIfAbsent(InstrumentEntity instrument) {
			if (this.failing) {
				throw new IllegalStateException("no connection");
			}
			return this.delegate.insertIfAbsent(instrument);
		}

		@Override
		public InstrumentEntity apply(String isin, List<InstrumentEntity.Change> changes,
				Long expectedVersion) {
			return this.delegate.apply(isin, changes, expectedVersion);
		}

		@Override
		public void delete(String isin) {
			this.delegate.delete(isin);
		}
	}

	/** Counts inserts, so "discovery is idempotent" is a measurement rather than an inference. */
	private static final class CountingStore implements InstrumentRepository {

		private final InstrumentRepository delegate = new InMemoryInstrumentRepository(CLOCK);

		private int inserts;

		private int reads;

		@Override
		public Optional<InstrumentEntity> find(String isin) {
			return this.delegate.find(isin);
		}

		@Override
		public List<InstrumentEntity> all() {
			this.reads++;
			return this.delegate.all();
		}

		@Override
		public boolean seed(InstrumentEntity shipped) {
			return this.delegate.seed(shipped);
		}

		@Override
		public boolean insertIfAbsent(InstrumentEntity instrument) {
			this.inserts++;
			return this.delegate.insertIfAbsent(instrument);
		}

		@Override
		public InstrumentEntity apply(String isin, List<InstrumentEntity.Change> changes,
				Long expectedVersion) {
			return this.delegate.apply(isin, changes, expectedVersion);
		}

		@Override
		public void delete(String isin) {
			this.delegate.delete(isin);
		}
	}
}
