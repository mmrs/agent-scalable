package capital.scalable.agent.reminders;

import java.time.LocalTime;

import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.service.ReminderService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A reminder's time of day carries no zone.
 *
 * <p>Written because it did. Stored through the driver's default a 09:00 reminder landed as
 * {@code 2026-08-27T07:00:00Z} — the creation day as noise, the machine's CEST offset baked in.
 *
 * <p>It read back correctly only while the process kept the zone that wrote it, so the suite was
 * green and the raw record was wrong. Move the box and the reminder fires two hours out.
 *
 * <p>A context test, not a repository one: the converter that fixes this lives in
 * {@code MongoConfiguration} and a bare template does not have it.
 */
@DisplayName("a reminder's time of day is stored without a zone")
class ReminderTimeIsZoneIndependentTest extends BaseIT {

	@Autowired
	private ReminderService reminders;

	@Autowired
	private MongoTemplate database;

	@Test
	@DisplayName("the stored offsetTime is text, and reads back as the time that was asked for")
	void theTimeOfDayIsText() {
		this.reminders.create("US6792951054", "look at it", AnchorKind.BEFORE_EARNINGS, null,
				0, LocalTime.of(9, 0), 1, "test");

		Document raw = this.database.getCollection("reminders").find().first();

		assertThat(raw).isNotNull();
		assertThat(raw.get("offsetTime"))
				.as("a date here carries the writing process's zone, and nothing says so")
				.isInstanceOf(String.class)
				.isEqualTo("09:00");
		assertThat(this.reminders.all())
				.singleElement()
				.satisfies(saved -> assertThat(saved.offsetTime()).isEqualTo(LocalTime.of(9, 0)));
	}
}
