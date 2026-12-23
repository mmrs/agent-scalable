package capital.scalable.agent.safety;

import java.util.Set;
import java.util.TreeSet;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.client.ScClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only the ingest layer reads the broker; everything else reads what it stored.
 *
 * <p>{@code PENDING} lists the readers not yet moved off the broker. It may only shrink: an entry
 * that no longer depends on the client fails the test until it is deleted from the list.
 */
class OnlyIngestReadsTheBrokerTest {

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	/** Where broker reads belong: the client's own package, its parsers, and ingest. */
	private static final Set<String> ALLOWED_PACKAGES = Set.of(
			"capital.scalable.agent.broker.",
			"capital.scalable.agent.ingest.");

	/** Rule 2's read-only sign-in, started on the user's request, and the client's wiring. */
	private static final Set<String> ALLOWED_CLASSES = Set.of(
			"capital.scalable.agent.chat.service.ChatSignInService",
			"capital.scalable.agent.mcp.SignInTools",
			"capital.scalable.agent.chat.config.ChatConfiguration",
			"capital.scalable.agent.portfolio.config.PortfolioConfiguration",
			"capital.scalable.agent.schedule.config.ScheduleConfiguration");

	/** Not yet store-only. Shrinks to empty as the change lands; never grows. */
	private static final Set<String> PENDING = Set.of();

	private static Set<String> dependants() {
		Set<String> found = new TreeSet<>();
		for (JavaClass type : PRODUCTION) {
			boolean uses = type.getDirectDependenciesFromSelf().stream()
					.anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(ScClient.class));
			if (uses && !type.isEquivalentTo(ScClient.class)) {
				found.add(type.getName().replaceFirst("\\$.*", ""));
			}
		}
		return found;
	}

	private static boolean allowed(String name) {
		return ALLOWED_CLASSES.contains(name) || ALLOWED_PACKAGES.stream().anyMatch(name::startsWith);
	}

	@Test
	@DisplayName("the scan sees the client's real users, so an empty result cannot pass vacuously")
	void scanFindsSomething() {
		assertThat(dependants()).contains("capital.scalable.agent.chat.service.ChatSignInService");
	}

	@Test
	@DisplayName("nothing outside ingest, the sign-in and wiring depends on the broker client")
	void onlyIngestReadsTheBroker() {
		Set<String> outside = new TreeSet<>(dependants());
		outside.removeIf(OnlyIngestReadsTheBrokerTest::allowed);

		assertThat(outside).as("readers must use the store; ingest is the only broker caller")
				.isSubsetOf(PENDING);
	}

	@Test
	@DisplayName("a pending reader that no longer touches the client is struck from the list")
	void pendingOnlyShrinks() {
		Set<String> stale = new TreeSet<>(PENDING);
		stale.removeAll(dependants());

		assertThat(stale).as("delete these from PENDING; they are store-only now").isEmpty();
	}
}
