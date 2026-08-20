package capital.scalable.agent.migration;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentDocumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.repository.MongoInstrumentRepository;

/**
 * Marks the instruments that never report earnings, so the sweep stops asking about them.
 *
 * <p>A fund has no earnings, so no market-data symbol would ever answer for one. Left alone it sits
 * in the refused list for ever — noise nobody can act on, in the one list that exists to say where
 * coverage is genuinely missing.
 *
 * <p>Deliberately a migration rather than a field on {@code set_instrument_override}: a parameter
 * there widens what the chat model may change on a real account, and
 * {@code InstrumentToolsTest.cannotReachASafetySetting} exists to make that a deliberate decision.
 *
 * <p>Classifying a fund is a once-ever change and does not need to be reachable from a phone.
 *
 * <p>A correction after this has run is a new {@code M00N}, as {@code M002} records for the same
 * reason.
 */
@Slf4j
@RequiredArgsConstructor
@ChangeUnit(id = "nonReportingInstruments-009", order = "009", author = "system")
public class M009NonReportingInstruments {

	/** Funds held or watched on this account. Not a general list — only what is followed. */
	private static final List<String> NEVER_REPORT = List.of(
			// Scalable MSCI AC World Xtrackers (Acc) — refused as SCWX.L on the current plan, and
			// an ETF regardless, so the refusal was never the reason it had no earnings.
			"LU2903252349",
			// Vanguard FTSE All-World. Carries no market-data symbol today, so it is already
			// skipped; named here so the reason is recorded rather than incidental.
			"IE00BK5BQT80");

	private final InstrumentDocumentRepository documents;

	/** The one clock, as everything else here takes it — never the JVM's. */
	private final Clock clock;

	@Execution
	public void changeSet() {
		markInto(new MongoInstrumentRepository(this.documents), Instant.now(this.clock));
	}

	@RollbackExecution
	public void rollback() {
		// Nothing. Unmarking would put the funds back into a list they can never leave on merit.
	}

	/**
	 * Sets the flag on each, creating the row when discovery has not reached it yet.
	 *
	 * <p>Public and static for the reason {@code M002}'s seeding is: a run with no migrator must be
	 * able to reach the same state.
	 *
	 * @return how many rows were changed
	 */
	public static int markInto(InstrumentRepository instruments, Instant now) {
		int marked = 0;
		for (String isin : NEVER_REPORT) {
			// Skipped when it already says so, and counted only when a row actually moved: the one
			// line an operator reads to confirm this ran must not report work it did not do.
			if (instruments.find(isin).map(row -> Boolean.FALSE.equals(row.reportsEarnings()))
					.orElse(false)) {
				continue;
			}
			InstrumentEntity.Change change = new InstrumentEntity.Change(now, "system",
					"a fund never reports earnings, so no symbol could cover it",
					"reportsEarnings", null, "false");
			instruments.apply(isin, List.of(change), null);
			marked++;
		}
		log.info("Instruments marked as never reporting earnings: {} of {}", marked,
				NEVER_REPORT.size());
		return marked;
	}
}
