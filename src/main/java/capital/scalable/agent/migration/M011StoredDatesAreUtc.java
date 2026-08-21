package capital.scalable.agent.migration;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Rewrites every zone-shifted date left by the old converter.
 *
 * <p>A {@code LocalDateTime} or {@code LocalDate} has no zone, so the driver's default
 * converter guessed the machine's when storing it — the Samsung sale executed 05:56Z and sat
 * on disk as 03:56Z. {@code MongoConfiguration} now pins UTC; these rows predate it.
 *
 * <p>Decoded with the old rule and re-encoded with the new one, rather than by adding a fixed
 * offset: the shift was one hour in winter and two in summer, and only the zone's own rules
 * know which applied to a given row.
 *
 * <p>The zone comes from the {@code localZone} bean, not from the machine: it is the zone
 * these rows were written through, and naming it is both the honest statement and the only
 * way this stays correct if it ever runs somewhere else.
 */
@Slf4j
@ChangeUnit(id = "storedDatesAreUtc-011", order = "011", author = "system")
public class M011StoredDatesAreUtc {

	/** Collection to the date-bearing fields it stores, by whether they carry a time. */
	private static final Map<String, List<String>> DATE_TIMES = Map.of(
			"trade_history", List.of("executedAt"),
			"alert_journal", List.of("at"));

	private static final Map<String, List<String>> DATES = Map.of(
			"earnings_calendar", List.of("date"),
			"earnings_refresh", List.of("coveredTo"));

	private final MongoTemplate mongo;

	private final ZoneId writtenIn;

	public M011StoredDatesAreUtc(MongoTemplate mongo, ZoneId localZone) {
		this.mongo = mongo;
		this.writtenIn = localZone;
	}

	@Execution
	public void toUtc() {
		DATE_TIMES.forEach((collection, fields) ->
				fields.forEach(field -> rewrite(collection, field, false)));
		DATES.forEach((collection, fields) ->
				fields.forEach(field -> rewrite(collection, field, true)));
	}

	private void rewrite(String collection, String field, boolean dateOnly) {
		var documents = this.mongo.getCollection(collection);
		int moved = 0;
		for (Document stored : documents.find(new Document(field, new Document("$type", "date")))) {
			Date was = stored.getDate(field);
			if (Objects.isNull(was)) {
				continue;
			}
			Date now = dateOnly ? asUtcDate(was) : asUtcDateTime(was);
			if (!now.equals(was)) {
				documents.updateOne(new Document("_id", stored.get("_id")),
						new Document("$set", new Document(field, now)));
				moved++;
			}
		}
		if (moved > 0) {
			log.info("Stored dates now UTC: {}.{} — {} document(s) corrected.",
					collection, field, moved);
		}
	}

	/** The wall time the old rule meant, stored as the instant the new rule means. */
	private Date asUtcDateTime(Date was) {
		LocalDateTime wall = LocalDateTime.ofInstant(was.toInstant(), this.writtenIn);
		return Date.from(wall.toInstant(ZoneOffset.UTC));
	}

	private Date asUtcDate(Date was) {
		LocalDate day = LocalDate.ofInstant(was.toInstant(), this.writtenIn);
		return Date.from(day.atStartOfDay(ZoneOffset.UTC).toInstant());
	}

	/**
	 * Nothing to undo: the rows are correct now and the old rule is gone, so putting the shift
	 * back would only restore the fault.
	 */
	@RollbackExecution
	public void rollback() {
	}
}
