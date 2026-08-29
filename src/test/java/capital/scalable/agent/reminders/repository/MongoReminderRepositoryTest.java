package capital.scalable.agent.reminders.repository;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.model.ReminderState;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reminders against a real database.
 *
 * <p>What only the real store shows: that an id is assigned on first save, that the evaluation
 * read returns pending rows and nothing else, and that a spent reminder stays findable rather than
 * disappearing — a reminder the user can no longer find is one they cannot tell from a lost one.
 */
@DisplayName("reminders in MongoDB")
class MongoReminderRepositoryTest {

	private static final String DATABASE = "agent_reminders_test";

	private static final String ISIN = "US6792951054";

	private static MongoTestSupport.Handle mongo;

	private static MongoReminderRepository reminders;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		reminders = new MongoReminderRepository(mongo.repository(ReminderDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.dropDatabase();
	}

	private static ReminderEntity pending(String isin, Integer limit) {
		return new ReminderEntity(null, isin, "wanted to buy near the earnings date",
				AnchorKind.BEFORE_EARNINGS, null, 1, LocalTime.of(8, 0), limit, 0, null, null,
				ReminderState.PENDING, null, "test", null, null);
	}

	@Test
	@DisplayName("a saved reminder is given an id and reads back as it was written")
	void aSavedReminderReadsBack() {
		ReminderEntity saved = reminders.save(pending(ISIN, 4));

		assertThat(saved.id()).isNotBlank();
		assertThat(reminders.find(saved.id())).hasValueSatisfying(found -> {
			assertThat(found.text()).isEqualTo("wanted to buy near the earnings date");
			assertThat(found.anchor()).isEqualTo(AnchorKind.BEFORE_EARNINGS);
			assertThat(found.limit()).isEqualTo(4);
			assertThat(found.offsetTime()).isEqualTo(LocalTime.of(8, 0));
		});
	}

	@Test
	@DisplayName("the evaluation read returns pending reminders and nothing else")
	void onlyPendingIsEvaluated() {
		reminders.save(pending(ISIN, 1));
		ReminderEntity spent = reminders.save(pending("US67066G1040", 1));
		reminders.save(new ReminderEntity(spent.id(), spent.isin(), spent.text(), spent.anchor(),
				spent.at(), spent.offsetDays(), spent.offsetTime(), spent.limit(), 1,
				LocalDate.of(2026, 11, 30), null, ReminderState.SPENT, spent.createdAt(),
				spent.createdBy(), spent.updatedAt(), spent.version()));

		assertThat(reminders.pending())
				.as("a spent reminder must not be evaluated again")
				.hasSize(1)
				.allSatisfy(found -> assertThat(found.isin()).isEqualTo(ISIN));
	}

	@Test
	@DisplayName("a spent reminder is still listed for its instrument")
	void aSpentReminderStaysFindable() {
		ReminderEntity saved = reminders.save(pending(ISIN, 1));
		reminders.save(new ReminderEntity(saved.id(), saved.isin(), saved.text(), saved.anchor(),
				saved.at(), saved.offsetDays(), saved.offsetTime(), saved.limit(), 1,
				LocalDate.of(2026, 11, 30), null, ReminderState.SPENT, saved.createdAt(),
				saved.createdBy(), saved.updatedAt(), saved.version()));

		assertThat(reminders.forInstrument(ISIN))
				.as("silently dropping the user's own words is the worse failure")
				.hasSize(1)
				.allSatisfy(found -> assertThat(found.state()).isEqualTo(ReminderState.SPENT));
	}

	@Test
	@DisplayName("a missed event is recorded without ending the reminder")
	void aMissRecordsWithoutSpending() {
		ReminderEntity saved = reminders.save(pending(ISIN, null));
		reminders.save(new ReminderEntity(saved.id(), saved.isin(), saved.text(), saved.anchor(),
				saved.at(), saved.offsetDays(), saved.offsetTime(), saved.limit(), 0, null,
				LocalDate.of(2026, 11, 30), ReminderState.PENDING, saved.createdAt(),
				saved.createdBy(), saved.updatedAt(), saved.version()));

		assertThat(reminders.pending())
				.as("missing one report does not end a reminder that has deliveries left")
				.hasSize(1)
				.allSatisfy(found -> {
					assertThat(found.lastMissedFor()).isEqualTo(LocalDate.of(2026, 11, 30));
					assertThat(found.deliveries()).isZero();
					assertThat(found.hasDeliveriesLeft()).isTrue();
				});
	}
}
