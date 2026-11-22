package capital.scalable.agent.safety;

import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.SettingsCatalogue;
import capital.scalable.agent.config.SettingsStore;

import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The protected settings cannot come from the database.
 *
 * <p>Two walls: the store skips a protected document, and {@code application.yaml}, which wins over
 * the database, holds every protected key. This pins the second: nothing protected ships in the seed,
 * every protected section is still in the yaml, and the two files never both hold a key.
 */
@DisplayName("protected settings stay in application.yaml")
class SettingsSeedTest {

	private static Set<String> yamlKeys() throws IOException {
		Set<String> keys = new TreeSet<>();
		for (var source : new YamlPropertySourceLoader()
				.load("application.yaml", new ClassPathResource("application.yaml"))) {
			for (String key : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
				if (key.startsWith("agent.")) {
					keys.add(key.replaceAll("\\[\\d+]", ""));
				}
			}
		}
		return keys;
	}

	@Test
	@DisplayName("no protected key ships in the seed")
	void seedHoldsNoProtectedKey() {
		assertThat(SettingsStore.seed().keySet())
				.as("a protected key in the seed would reach the database and the console")
				.isNotEmpty()
				.noneMatch(SettingsCatalogue::isProtected);
	}

	@Test
	@DisplayName("the seed and the yaml never both hold a key")
	void noKeyInBoth() throws IOException {
		Set<String> both = new TreeSet<>(yamlKeys());
		both.retainAll(SettingsStore.seed().keySet());

		assertThat(both).as("the yaml would silently win, and the database value would read as live")
				.isEmpty();
	}

	@Test
	@DisplayName("every protected section that exists is held by the yaml, which beats the database")
	void everyProtectedSectionIsInTheYaml() throws IOException {
		Set<String> yaml = yamlKeys();

		assertThat(SettingsCatalogue.PROTECTED)
				.filteredOn(root -> !root.equals("agent.mode"))   // named for the future; no key yet
				.allSatisfy(root -> assertThat(yaml)
						.as("%s is protected, so application.yaml must hold it", root)
						.anyMatch(key -> key.equals(root) || key.startsWith(root + ".")));
	}

	@Test
	@DisplayName("every key the yaml holds under agent is protected or a host path")
	void yamlHoldsOnlyProtectedKeys() throws IOException {
		assertThat(yamlKeys())
				.as("an unprotected tunable left in the yaml can never be changed from the database")
				.allMatch(key -> SettingsCatalogue.isProtected(key)
						|| key.equals("agent.broker.session-file"));
	}
}
