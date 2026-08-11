package capital.scalable.agent.config;

import java.util.Collection;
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
import org.springframework.data.mongodb.config.AbstractMongoClientConfiguration;

/**
 * The MongoDB client, configured explicitly — the salesforce-mediator convention: majority
 * write concern with journalling and a bounded timeout, majority reads from the primary, and
 * the standard UUID representation, rather than whatever the driver defaults to.
 *
 * <p>One deviation from that template, and it is this project's own rule: the whole
 * configuration backs off when no URI is set, because running with no database is a legitimate
 * mode here — state falls back to memory and says so — where salesforce-mediator simply
 * requires its database.
 */
@Configuration
@ConditionalOnExpression("!'${spring.mongodb.uri:}'.isEmpty()")
public class MongoConfig extends AbstractMongoClientConfiguration {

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
