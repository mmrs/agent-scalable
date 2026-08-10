package capital.scalable.agent.config;

import java.util.concurrent.TimeUnit;

import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import io.mongock.driver.api.driver.ConnectionDriver;
import io.mongock.driver.mongodb.sync.v4.driver.MongoSync4Driver;
import lombok.val;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Mongock's connection, the salesforce-mediator convention: the runner comes from
 * {@code @EnableMongock} on the application class and the {@code mongock.*} properties; this
 * supplies only the driver, with the same majority concerns as {@link MongoConfig}.
 *
 * <p>Backs off with the client when no URI is set — a database-less run has nothing to migrate,
 * and {@code mongock.enabled} must then be false (the test profile sets exactly that).
 */
@Configuration
@ConditionalOnExpression("!'${spring.mongodb.uri:}'.isEmpty()")
public class MongockConfig {

	@Value("${spring.mongodb.database}")
	private String databaseName;

	@Bean
	ConnectionDriver connectionDriver(MongoClient mongoClient) {
		val driver = MongoSync4Driver.withDefaultLock(mongoClient, this.databaseName);
		driver.setWriteConcern(WriteConcern.MAJORITY.withJournal(true).withWTimeout(5,
				TimeUnit.SECONDS));
		driver.setReadConcern(ReadConcern.MAJORITY);
		driver.setReadPreference(ReadPreference.primary());
		return driver;
	}
}
