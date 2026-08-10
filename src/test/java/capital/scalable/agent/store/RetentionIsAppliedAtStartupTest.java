package capital.scalable.agent.store;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Retention is not merely configured — it runs.
 *
 * <p>The defect this closes was invisible to every existing guard: the {@code RetentionIndexes}
 * bean was built at startup and {@code apply()} was called from nowhere but tests, so no window was
 * ever enforced against a real database. {@code NothingIsBuiltAndUnreachableTest} did not catch it
 * because the class *is* referenced — it is constructed by a {@code @Bean} method. Construction is
 * not use, and for a class whose entire purpose is one side effect, only the call counts.
 *
 * <p>That mattered more than it looks: the usage journal gains a document per outbound call and is
 * the only collection that grows without bound, so "retention exists" and "retention runs" differ
 * by the whole size of the database.
 */
class RetentionIsAppliedAtStartupTest {

	@SuppressWarnings("unchecked")
	private static ObjectProvider<RetentionIndexes> providerOf(RetentionIndexes value) {
		ObjectProvider<RetentionIndexes> provider = mock(ObjectProvider.class);
		given(provider.getIfAvailable()).willReturn(value);
		return provider;
	}

	private static void run(ApplicationRunner runner) throws Exception {
		runner.run(null);
	}

	@Test
	@DisplayName("a live run applies retention")
	void liveRunApplies() throws Exception {
		RetentionIndexes indexes = mock(RetentionIndexes.class);

		run(new StoreConfiguration().applyRetention(providerOf(indexes), ""));

		verify(indexes).applyAndReport();
	}

	@Test
	@DisplayName("a fixture run leaves the database alone")
	void fixtureRunDoesNotTouchTheDatabase() throws Exception {
		// Index changes are writes. A fixture run must leave the real database exactly as it found
		// it, for the same reason it must not stamp the live cycle clock.
		RetentionIndexes indexes = mock(RetentionIndexes.class);

		run(new StoreConfiguration().applyRetention(providerOf(indexes), "tests/fixtures"));

		verify(indexes, never()).applyAndReport();
	}

	@Test
	@DisplayName("no database is not an error")
	void withoutADatabaseNothingHappens() {
		// A run with no store is a legitimate configuration, not a failure to report: the assertion
		// is the absence of an exception, stated rather than implied by the test simply finishing.
		assertThatCode(() -> new StoreConfiguration().applyRetention(providerOf(null), "").run(null))
				.doesNotThrowAnyException();
	}
}
