package capital.scalable.agent.config.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * One instrument, as the agent knows it: what to call it, what symbol its earnings are under, and how
 * it is judged.
 *
 * <p>The whole table, not deltas over a tracked file: seeded by {@code M002SeedInstruments} and changed
 * from chat, so a mute is one write rather than a file edit inside the jar plus a restart per machine.
 *
 * <p>No TTL, ever. An expiring row would un-mute a name the user silenced.
 *
 * @param createdReason the sentence that first asked for this, kept outside {@code history} because
 *     that list is capped and drops its oldest entry first
 * @param createdBy the path the row arrived by — seed, discovery, or a sentence in chat — not an
 *     identity; there is one user here
 * @param expiresAt for a mute meant to be temporary. A mute nobody remembers is indistinguishable
 *     from a rule that stopped working.
 */
@Document("instruments")
public record InstrumentEntity(

		@Id String isin,

		String name,
		String financeSymbol,
		Boolean muted,
		String note,
		BigDecimal verdictSellProfitPct,
		BigDecimal verdictBuyDipPct,

		/**
		 * False for an instrument that never reports earnings, so the sweep leaves it alone.
		 *
		 * <p>An ETF is the case this exists for. It is not a coverage gap and no symbol fixes it —
		 * without this, a fund sits in the refused list for ever as noise nobody can act on.
		 *
		 * <p>Null means the ordinary case, which is that it does report. Clearing the market-data
		 * symbol would not serve: discovery refills a blank one from the ISIN lookup.
		 */
		Boolean reportsEarnings,

		/**
		 * Filled by Spring Data's auditing callback, which runs on a save and never on an update
		 * document — the reason the repository saves an entity rather than composing {@code $set}.
		 */
		@CreatedDate Instant createdAt,

		String createdBy,
		String createdReason,

		@LastModifiedDate Instant updatedAt,

		String updatedBy,

		/** Optimistic locking, because two machines write to the same account. */
		@Version Long version,

		Instant expiresAt,

		List<Change> history) {

	public static final int HISTORY_LIMIT = 50;

	/**
	 * One field's movement, with the sentence that caused it.
	 *
	 * <p>The timestamps overwrite in place, so they cannot say what a value was before — which is the
	 * question worth answering when a verdict's behaviour shifts.
	 */
	public record Change(Instant at, String by, String reason, String field, String from,
			String to) {
	}

	/**
	 * The fields a change may name.
	 *
	 * <p>An enum rather than a string allow-list beside a switch — two lists kept in step by hand, where
	 * a fifth field added to one and forgotten in the other fell through and wrote something else while
	 * reporting success. {@link #with} switches exhaustively, so a new constant is a compile error.
	 */
	public enum Field {

		MUTED("muted"),
		FINANCE_SYMBOL("financeSymbol"),
		VERDICT_SELL_PROFIT_PCT("verdictSellProfitPct"),
		VERDICT_BUY_DIP_PCT("verdictBuyDipPct"),
		REPORTS_EARNINGS("reportsEarnings");

		private final String key;

		Field(String key) {
			this.key = key;
		}

		/** The name as it appears in a {@link Change} and in the stored document. */
		public String key() {
			return this.key;
		}

		/**
		 * @throws IllegalArgumentException naming the field, because the whole reason the table left
		 *     YAML was that an unrecognised key looked exactly like success
		 */
		public static Field of(String name) {
			for (Field field : values()) {
				if (field.key.equals(name)) {
					return field;
				}
			}
			throw new IllegalArgumentException("not a settable field: " + name);
		}
	}

	public InstrumentEntity {
		history = CollectionUtils.isEmpty(history) ? List.of() : List.copyOf(history);
	}

	/**
	 * A row for an instrument on the account that the seed does not cover.
	 *
	 * <p>{@code financeSymbol} stays null rather than being guessed from the name: RNMBY and RHM.DE
	 * are different instruments, and a guess would return another company's earnings while looking
	 * like coverage. The table may fill it before inserting — but only from an exact ISIN lookup.
	 */
	public static InstrumentEntity discovered(String isin) {
		return discovered(isin, null);
	}

	/**
	 * The same, with the broker's name for it.
	 *
	 * @param name as the broker names the instrument, or null when it gave none
	 */
	public static InstrumentEntity discovered(String isin, String name) {
		return new InstrumentEntity(isin, StringUtils.hasText(name) ? name.strip() : null, null, null, null, null, null, null, null,
				"discovery", "first seen while reading the account", null, "discovery", null, null,
				List.of());
	}

	/** An empty row, so a first change to an unknown instrument has something to apply to. */
	public static InstrumentEntity empty(String isin, String by, String reason) {
		return new InstrumentEntity(isin, null, null, null, null, null, null, null, null, by, reason,
				null, by, null, null, List.of());
	}

	public boolean isMuted() {
		return Boolean.TRUE.equals(this.muted);
	}

	/** Expired rows stop applying rather than being deleted, so the history survives them. */
	public boolean isActive(Instant now) {
		return Objects.isNull(this.expiresAt) || this.expiresAt.isAfter(now);
	}

	/**
	 * This row with {@code changes} applied and recorded.
	 *
	 * <p>Shared by both repositories, so the field allow-list, the history cap and "who last touched
	 * this" are decided once rather than twice.
	 */
	public InstrumentEntity with(List<Change> changes) {
		Boolean nextMuted = this.muted;
		Boolean nextReports = this.reportsEarnings;
		String nextSymbol = this.financeSymbol;
		BigDecimal nextSell = this.verdictSellProfitPct;
		BigDecimal nextBuy = this.verdictBuyDipPct;

		for (Change change : changes) {
			// No default branch: the switch is exhaustive over Field, so adding a fifth settable
			// field will not compile until it is handled here.
			switch (Field.of(change.field())) {
				case MUTED -> nextMuted = Objects.isNull(change.to()) ? null : Boolean.valueOf(change.to());
				case FINANCE_SYMBOL -> nextSymbol = change.to();
				case VERDICT_SELL_PROFIT_PCT -> nextSell = decimal(change.to());
				case VERDICT_BUY_DIP_PCT -> nextBuy = decimal(change.to());
				case REPORTS_EARNINGS -> nextReports =
						Objects.isNull(change.to()) ? null : Boolean.valueOf(change.to());
			}
		}

		List<Change> next = new ArrayList<>(this.history());
		next.addAll(changes);
		if (next.size() > HISTORY_LIMIT) {
			// Oldest out first, so the origin stays in createdReason where truncation cannot reach it.
			next = new ArrayList<>(next.subList(next.size() - HISTORY_LIMIT, next.size()));
		}

		return new InstrumentEntity(this.isin, this.name, nextSymbol, nextMuted, this.note, nextSell,
				nextBuy, nextReports, this.createdAt, this.createdBy,
				Objects.isNull(this.createdReason) && !changes.isEmpty() ? changes.get(0).reason()
						: this.createdReason,
				this.updatedAt,
				changes.isEmpty() ? this.updatedBy : changes.get(changes.size() - 1).by(),
				this.version, this.expiresAt, next);
	}

	/**
	 * This row with anything the seed knows and it does not.
	 *
	 * <p>Fills nulls only, so a value somebody set survives. Exists because discovery can reach an
	 * instrument before the seeding migration does, and a blank row would otherwise block the shipped
	 * name and symbol permanently — the migration records itself as executed and never retries.
	 *
	 * @return this row unchanged when it already knows everything, so the caller can skip the write
	 */
	public InstrumentEntity completedBy(InstrumentEntity seed) {
		// orElse, not requireNonNullElse: both sides are legitimately null for most rows.
		InstrumentEntity merged = new InstrumentEntity(this.isin,
				Optional.ofNullable(this.name).orElse(seed.name()),
				Optional.ofNullable(this.financeSymbol).orElse(seed.financeSymbol()),
				Optional.ofNullable(this.muted).orElse(seed.muted()),
				Optional.ofNullable(this.note).orElse(seed.note()),
				Optional.ofNullable(this.verdictSellProfitPct).orElse(seed.verdictSellProfitPct()),
				Optional.ofNullable(this.verdictBuyDipPct).orElse(seed.verdictBuyDipPct()),
				Optional.ofNullable(this.reportsEarnings).orElse(seed.reportsEarnings()),
				this.createdAt, this.createdBy, this.createdReason, this.updatedAt, this.updatedBy,
				this.version, this.expiresAt, this.history);
		return merged.equals(this) ? this : merged;
	}

	private static BigDecimal decimal(String value) {
		return StringUtils.hasText(value) ? new BigDecimal(value) : null;
	}
}
