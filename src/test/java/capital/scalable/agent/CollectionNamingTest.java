package capital.scalable.agent;

import java.util.List;
import java.util.regex.Pattern;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.data.mongodb.core.mapping.Document;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Collections are named {@code snake_case} (docs/conventions.md §2).
 *
 * <p>Checked against every {@code @Document} annotation rather than written down and hoped for.
 * Mongock's own {@code mongockChangeLog}/{@code mongockLock} are the library's names and are not
 * declared by an entity here, so they never reach this rule.
 */
class CollectionNamingTest {

	private static final Pattern SNAKE_CASE = Pattern.compile("[a-z]+(_[a-z]+)*");

	private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	@Test
	@DisplayName("every declared collection name is snake_case")
	void collectionsAreSnakeCase() {
		List<String> collections = PRODUCTION_CLASSES.stream()
				.filter(type -> type.isAnnotatedWith(Document.class))
				.map(type -> type.getAnnotationOfType(Document.class))
				.map(document -> document.collection().isEmpty() ? document.value()
						: document.collection())
				.toList();

		// The guard must be able to fail: an empty scan would pass vacuously and read as clean.
		assertThat(collections).as("no @Document entities found — the scan is broken, not clean")
				.isNotEmpty()
				.contains("instruments");

		assertThat(collections)
				.as("collection names are snake_case, per docs/conventions.md §2")
				.allSatisfy(name -> assertThat(name).matches(SNAKE_CASE));
	}
}
