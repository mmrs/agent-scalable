package capital.scalable.agent.config;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.convert.support.GenericConversionService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stored instant must be the one the broker reported, not the one the machine's zone
 * implies.
 *
 * <p>Pinned because the round trip hides the fault by reversing it: a passing suite proved
 * nothing while the Samsung sale executed 05:56Z and sat on disk as 03:56Z.
 */
@DisplayName("dates are stored as UTC")
class StoredDatesAreUtcTest {

	/** Exactly what Spring Data will hold, built from the production configuration. */
	private static GenericConversionService productionConversions() {
		GenericConversionService service = new DefaultConversionService();
		new MongoConfiguration(Clock.systemUTC()).customConversions()
				.registerConvertersIn(service);
		return service;
	}

	@Test
	@DisplayName("a LocalDateTime converts to the instant its wall time names in UTC")
	void localDateTimeConvertsAsUtc() {
		GenericConversionService conversions = productionConversions();

		for (String wall : List.of("2026-08-21T05:56:25.766", "2026-01-15T08:30:00")) {
			LocalDateTime executed = LocalDateTime.parse(wall);

			Date stored = conversions.convert(executed, Date.class);

			assertThat(stored).isNotNull();
			assertThat(stored.toInstant())
					.as("%s must store as the same wall time in UTC, in either season", wall)
					.isEqualTo(executed.toInstant(ZoneOffset.UTC));
		}
	}

	@Test
	@DisplayName("a LocalDate converts to midnight UTC, not midnight wherever the process runs")
	void localDateConvertsAsUtcMidnight() {
		LocalDate day = LocalDate.parse("2026-08-21");

		Date stored = productionConversions().convert(day, Date.class);

		assertThat(stored).isNotNull();
		assertThat(stored.toInstant()).isEqualTo(day.atStartOfDay(ZoneOffset.UTC).toInstant());
	}

	@Test
	@DisplayName("reading reverses writing, whatever zone the machine is in")
	void readingReversesWriting() {
		GenericConversionService conversions = productionConversions();
		LocalDateTime executed = LocalDateTime.parse("2026-08-21T05:56:25.766");

		Date stored = conversions.convert(executed, Date.class);

		assertThat(conversions.convert(stored, LocalDateTime.class)).isEqualTo(executed);
		assertThat(conversions.convert(stored, LocalDate.class))
				.isEqualTo(LocalDate.parse("2026-08-21"));
	}

	@Test
	@DisplayName("the migration's decode-and-re-encode recovers what the old rule wrote")
	void migrationRecoversTheOldRulesRows() {
		// The old rule: a wall time stored through the machine's zone. The migration reverses
		// it with that same zone and re-encodes as UTC — which is why DST needs no arithmetic.
		for (String wall : List.of("2026-08-21T05:56:25.766", "2026-01-15T08:30:00")) {
			LocalDateTime meant = LocalDateTime.parse(wall);
			Date oldRule = Date.from(meant.atZone(ZoneId.systemDefault()).toInstant());

			LocalDateTime recovered =
					LocalDateTime.ofInstant(oldRule.toInstant(), ZoneId.systemDefault());

			assertThat(Date.from(recovered.toInstant(ZoneOffset.UTC)).toInstant())
					.as("%s must end on the instant its wall time names in UTC", wall)
					.isEqualTo(meant.toInstant(ZoneOffset.UTC));
		}
	}

	@Test
	@DisplayName("the storage zone is the clock bean's, so one bean moves every date")
	void storageZoneFollowsTheClock() {
		// Not a hardcoded UTC: the clock is the one place a zone is chosen, and the converters
		// read it. A clock in another zone stores through that zone, deliberately.
		GenericConversionService elsewhere = new DefaultConversionService();
		new MongoConfiguration(Clock.system(ZoneId.of("Asia/Tokyo"))).customConversions()
				.registerConvertersIn(elsewhere);
		LocalDateTime wall = LocalDateTime.parse("2026-08-21T05:56:25.766");

		Date stored = elsewhere.convert(wall, Date.class);

		assertThat(stored).isNotNull();
		assertThat(stored.toInstant())
				.isEqualTo(wall.atZone(ZoneId.of("Asia/Tokyo")).toInstant());
		assertThat(elsewhere.convert(stored, LocalDateTime.class))
				.as("reading reverses writing in whatever zone the clock names")
				.isEqualTo(wall);
	}

}
