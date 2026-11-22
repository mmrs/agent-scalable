package capital.scalable.agent.config;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.util.StringUtils;

/**
 * Puts the {@code settings} collection into the environment before anything binds from it.
 *
 * <p>Not an {@code EnvironmentPostProcessor}: a test's container URI arrives through
 * {@code @DynamicPropertySource}, which reaches the environment only after those have run.
 *
 * <p>The registry post-processor registered here runs at refresh, after every property source is in
 * place and before configuration classes are parsed, so conditions, placeholders and every
 * {@code @ConfigurationProperties} record see the database values.
 *
 * <p>Seeds missing keys from {@code settings-seed.yaml}, then adds the collection as the
 * lowest-precedence source: {@code application.yaml} and the profile files win for any key they
 * hold. An unreachable database stops the launch, as a missing collection already does.
 */
@Slf4j
public class SettingsPropertySourceInitializer
		implements ApplicationContextInitializer<ConfigurableApplicationContext> {

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		ConfigurableEnvironment environment = context.getEnvironment();
		context.addBeanFactoryPostProcessor(new Loader(environment));
	}

	/** Adds the source once per environment, so a nested or refreshed context does not read twice. */
	static void load(ConfigurableEnvironment environment) {
		MutablePropertySources sources = environment.getPropertySources();
		if (sources.contains(SettingsStore.PROPERTY_SOURCE)) {
			return;
		}
		String uri = environment.getProperty("spring.mongodb.uri", "");
		String database = environment.getProperty("spring.mongodb.database", "");
		if (!StringUtils.hasText(uri) || !StringUtils.hasText(database)) {
			throw new IllegalStateException("Settings are read from MongoDB before the context "
					+ "starts, and spring.mongodb.uri or spring.mongodb.database is empty.");
		}
		if (List.of(environment.getActiveProfiles()).contains("prod")
				&& (uri.contains("localhost") || uri.contains("127.0.0.1"))) {
			// ProdDatabaseGuard says the same later; by then the dev database would have been seeded.
			throw new IllegalStateException("The prod profile is pointed at a local database; "
					+ "settings are not read from it.");
		}
		try (MongoClient client = MongoClients.create(uri)) {
			MongoCollection<Document> settings = client.getDatabase(database)
					.getCollection(SettingsStore.COLLECTION);
			// No Clock bean exists yet; the same UTC clock the bean returns.
			List<String> seeded = SettingsStore.seedMissing(settings, SettingsStore.seed(),
					Instant.now(new TimeConfiguration().clock()));
			if (!seeded.isEmpty()) {
				log.info("Seeded {} settings from {}: {}", seeded.size(), SettingsStore.SEED,
						seeded);
			}
			int described = SettingsStore.describe(settings, SettingsStore.descriptions());
			if (described > 0) {
				log.info("Updated the description of {} settings from {} and {}", described,
						SettingsStore.DESCRIPTIONS, SettingsStore.SEED);
			}
			Map<String, Object> values = SettingsStore.read(settings);
			if (sources.contains("defaultProperties")) {
				sources.addBefore("defaultProperties", SettingsStore.propertySource(values));
			}
			else {
				sources.addLast(SettingsStore.propertySource(values));
			}
			log.info("Settings loaded: {} keys from {}.{}", values.size(), database,
					SettingsStore.COLLECTION);
		}
	}

	private record Loader(ConfigurableEnvironment environment)
			implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

		@Override
		public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
			load(this.environment);
		}

		@Override
		public int getOrder() {
			return Ordered.HIGHEST_PRECEDENCE;
		}
	}
}
