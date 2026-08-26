package capital.scalable.agent.broker.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.exception.BrokerException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Retrying the wrong failure is worse than not retrying at all: it delays a message the user needs
 * and, for a rate limit, makes the situation worse.
 */
class RetryPolicyTest {

	private final List<Long> waits = new ArrayList<>();

	private RetryPolicy policy() {
		return new RetryPolicy(3, Duration.ofMillis(100), 4, this.waits::add);
	}

	@Nested
	@DisplayName("what is not retried")
	class NeverRetried {

		@Test
		@DisplayName("an expired session needs a person, not another attempt")
		void sessionExpiredIsNotRetried() {
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(BrokerException.SessionExpired.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						throw new BrokerException.SessionExpired();
					}));

			assertThat(calls).hasValue(1);
			assertThat(RetryPolicyTest.this.waits).isEmpty();
		}

		@Test
		@DisplayName("an un-allow-listed installation needs an email, not another attempt")
		void notAllowListedIsNotRetried() {
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(BrokerException.NotAllowListed.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						throw new BrokerException.NotAllowListed();
					}));

			assertThat(calls).hasValue(1);
		}

		@Test
		@DisplayName("a missing binary needs an install, not another attempt")
		void notInstalledIsNotRetried() {
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(BrokerException.NotInstalled.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						throw new BrokerException.NotInstalled("sc", new RuntimeException());
					}));

			assertThat(calls).hasValue(1);
			assertThat(RetryPolicyTest.this.waits).isEmpty();
		}

		@Test
		@DisplayName("a record the broker says is gone stays gone, so it is not retried")
		void notFoundIsNotRetried() {
			// The retraction check asks this deliberately: retried, every confirmed retraction
			// cost three identical calls and two backoff sleeps inside the deep pass.
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(BrokerException.NotFound.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						throw new BrokerException.NotFound("gone");
					}));

			assertThat(calls).hasValue(1);
			assertThat(RetryPolicyTest.this.waits).isEmpty();
		}

		@Test
		@DisplayName("a refused command is refused every time, so it is not retried")
		void forbiddenIsNotRetried() {
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(CommandGuard.ForbiddenCommandException.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						new CommandGuard(List.of("broker trade"), List.of()).check("broker trade");
						return null;
					}));

			assertThat(calls).hasValue(1);
		}
	}

	@Nested
	@DisplayName("what is retried")
	class Retried {

		@Test
		@DisplayName("a transient failure is retried up to the limit")
		void transientIsRetried() {
			AtomicInteger calls = new AtomicInteger();

			assertThatExceptionOfType(BrokerException.class).isThrownBy(() ->
					policy().execute(() -> {
						calls.incrementAndGet();
						throw new BrokerException("timed out");
					}));

			assertThat(calls).hasValue(3);
		}

		@Test
		@DisplayName("a call that succeeds on a later attempt returns its value")
		void recoversAfterFailure() {
			AtomicInteger calls = new AtomicInteger();

			String result = policy().execute(() -> {
				if (calls.incrementAndGet() < 3) {
					throw new BrokerException("timed out");
				}
				return "ok";
			});

			assertThat(result).isEqualTo("ok");
			assertThat(calls).hasValue(3);
		}

		@Test
		@DisplayName("a first-attempt success never waits")
		void successNeverWaits() {
			assertThat(policy().execute(() -> "ok")).isEqualTo("ok");
			assertThat(RetryPolicyTest.this.waits).isEmpty();
		}

		@Test
		@DisplayName("the last attempt is not followed by a wait nobody benefits from")
		void exhaustedPolicyDoesNotWaitAgain() {
			// Three attempts means two gaps. A third wait delays the failure the caller already has.
			assertThatExceptionOfType(BrokerException.class).isThrownBy(() ->
					policy().execute(() -> {
						throw new BrokerException("timed out");
					}));

			assertThat(RetryPolicyTest.this.waits).hasSize(2);
		}
	}

	@Nested
	@DisplayName("a rate limit is treated differently")
	class RateLimit {

		@Test
		@DisplayName("it waits far longer than an ordinary retry")
		void waitsLonger() {
			// Retrying a rate limit at the ordinary cadence is the same mistake faster.
			assertThatExceptionOfType(BrokerException.RateLimited.class).isThrownBy(() ->
					policy().execute(() -> {
						throw new BrokerException.RateLimited("too many");
					}));

			assertThat(RetryPolicyTest.this.waits).isNotEmpty();
			assertThat(RetryPolicyTest.this.waits.get(0)).isGreaterThanOrEqualTo(400L);
		}

		@Test
		@DisplayName("each refusal waits longer than the last")
		void waitGrows() {
			assertThatExceptionOfType(BrokerException.RateLimited.class).isThrownBy(() ->
					policy().execute(() -> {
						throw new BrokerException.RateLimited("too many");
					}));

			assertThat(RetryPolicyTest.this.waits).isSorted();
			assertThat(RetryPolicyTest.this.waits.get(RetryPolicyTest.this.waits.size() - 1))
					.isGreaterThan(RetryPolicyTest.this.waits.get(0));
		}

		@Test
		@DisplayName("an ordinary failure waits the plain backoff, not the rate-limit one")
		void ordinaryFailureWaitsLess() {
			policyCatching(() -> {
				throw new BrokerException("timed out");
			});

			assertThat(RetryPolicyTest.this.waits).allMatch(wait -> wait == 100L);
		}

		private void policyCatching(Supplier<Object> call) {
			try {
				policy().execute(call);
			}
			catch (BrokerException expected) {
				// asserted on the recorded waits
			}
		}
	}
}
