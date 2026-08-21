package capital.scalable.agent.config;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import lombok.val;
import org.bson.UuidRepresentation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.mongodb.config.AbstractMongoClientConfiguration;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

/**
 * The MongoDB client, configured explicitly rather than left to driver defaults: majority
 * write concern with journalling and a bounded timeout, majority reads from the primary, and
 * the standard UUID representation, rather than whatever the driver defaults to.
 *
 * <p>One rule of this project's own: the whole configuration backs off when no URI is set,
 * because running with no database is a legitimate mode here — state falls back to memory and
 * says so, rather than the database being required outright.
 */
@Configuration
@ConditionalOnExpression("!'${spring.mongodb.uri:}'.isEmpty()")
public class MongoConfiguration extends AbstractMongoClientConfiguration {

	/** The one clock, for the one zone dates are stored in — see {@link #customConversions()}. */
	private final Clock clock;

	public MongoConfiguration(Clock clock) {
		this.clock = clock;
	}

	@Value("${spring.mongodb.uri}")
	private String mongoUri;

	@Value("${spring.mongodb.database}")
	private String databaseName;

	@Override
	protected String getDatabaseName() {
		return this.databaseName;
	}

	@Override
	protected Collection<String> getMappingBasePackages() {
		// The default is this class's package, which holds no entities; without this the
		// mapping context never learns them and the index resolver has nothing to resolve.
		return List.of("capital.scalable.agent");
	}

	/**
	 * Dates and times are stored as UTC, not as the machine's zone.
	 *
	 * <p>A {@code LocalDateTime} carries no zone, so the driver has to choose one to turn it
	 * into a stored instant, and its default choice is the machine's.
	 *
	 * <p>The value round-trips — the same guess reverses it — but the document is wrong for
	 * anyone else: the Samsung sale executed 05:56Z and sat on disk as 03:56Z.
	 *
	 * <p>Taken from the shared {@code Clock} bean, so the storage zone has one home: change
	 * that bean and every date follows. Migration M011 corrected what the old rule wrote — a
	 * later change of the bean's zone would need its own.
	 */
	@Override
	public MongoCustomConversions customConversions() {
		ZoneId zone = this.clock.getZone();
		return new MongoCustomConversions(List.of(
				new LocalDateTimeToDate(zone), new DateToLocalDateTime(zone),
				new LocalDateToDate(zone), new DateToLocalDate(zone)));
	}

	@WritingConverter
	record LocalDateTimeToDate(ZoneId zone) implements Converter<LocalDateTime, Date> {

		@Override
		public Date convert(LocalDateTime source) {
			return Date.from(source.atZone(this.zone).toInstant());
		}
	}

	@ReadingConverter
	record DateToLocalDateTime(ZoneId zone) implements Converter<Date, LocalDateTime> {

		@Override
		public LocalDateTime convert(Date source) {
			return LocalDateTime.ofInstant(source.toInstant(), this.zone);
		}
	}

	/** A date has no time either; midnight in the clock's zone, not wherever the process runs. */
	@WritingConverter
	record LocalDateToDate(ZoneId zone) implements Converter<LocalDate, Date> {

		@Override
		public Date convert(LocalDate source) {
			return Date.from(source.atStartOfDay(this.zone).toInstant());
		}
	}

	@ReadingConverter
	record DateToLocalDate(ZoneId zone) implements Converter<Date, LocalDate> {

		@Override
		public LocalDate convert(Date source) {
			return LocalDate.ofInstant(source.toInstant(), this.zone);
		}
	}

	@Override
	@Bean
	public MongoClient mongoClient() {
		val connectionString = new ConnectionString(this.mongoUri);
		val settings = MongoClientSettings.builder()
				.applyConnectionString(connectionString)
				.writeConcern(WriteConcern.MAJORITY.withJournal(true).withWTimeout(5,
						TimeUnit.SECONDS))
				.readConcern(ReadConcern.MAJORITY)
				.readPreference(ReadPreference.primary())
				.uuidRepresentation(UuidRepresentation.STANDARD)
				.build();
		return MongoClients.create(settings);
	}
}
