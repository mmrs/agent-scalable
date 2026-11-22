package capital.scalable.agent.console;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.security.authentication.ott.GenerateOneTimeTokenRequest;
import org.springframework.security.authentication.ott.OneTimeTokenAuthenticationToken;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.entity.LoginCodeEntity;
import capital.scalable.agent.console.repository.LoginCodeRepository;
import capital.scalable.agent.console.service.LoginCodeService;
import capital.scalable.agent.console.service.LoginCodeService.IssuedCode;
import capital.scalable.agent.console.service.LoginCodeService.Outcome;
import capital.scalable.agent.console.service.LoginRateLimitService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Each case is a way a code could have been issued, kept or accepted when it should not. */
class LoginCodeServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-20T10:00:00Z");

	private final MutableClock clock = new MutableClock(NOW);

	private final AtomicReference<LoginCodeEntity> stored = new AtomicReference<>();

	private final LoginCodeRepository codes = storing();

	private LoginCodeService service(String email, int codesPerHour) {
		ConsoleProperties.Login login = new ConsoleProperties.Login(email, Duration.ofMinutes(5), 5,
				codesPerHour, 100, Duration.ofMinutes(10), Duration.ofDays(14), Duration.ofSeconds(30),
				Duration.ofMinutes(1), 10_000, 20, 10_000);
		return new LoginCodeService(login, this.codes, new LoginRateLimitService(login, this.clock),
				this.clock);
	}

	@Test
	@DisplayName("the configured address is issued a stored, hashed six-digit code")
	void issuesForTheConfiguredAddress() {
		IssuedCode code = service("Owner@Example.com", 5).generate(request(" owner@example.com "));

		assertThat(code.outcome()).isEqualTo(Outcome.ISSUED);
		assertThat(code.getTokenValue()).matches("\\d{6}");
		assertThat(code.getUsername()).isEqualTo("owner@example.com");
		assertThat(this.stored.get().hash()).isNotEqualTo(code.getTokenValue())
				.doesNotContain(code.getTokenValue());
	}

	@Test
	@DisplayName("any other address is told nothing different, and nothing is stored")
	void otherAddressIsNotStored() {
		IssuedCode code = service("owner@example.com", 5).generate(request("stranger@example.com"));

		assertThat(code.outcome()).isEqualTo(Outcome.NOT_ALLOWED);
		verify(this.codes, never()).save(any());
	}

	@Test
	@DisplayName("an empty configured address issues to nobody and accepts nothing")
	void emptyMeansNobody() {
		LoginCodeService service = service("", 5);

		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.NOT_ALLOWED);
		assertThat(service.consume(new OneTimeTokenAuthenticationToken("123456"))).isNull();
	}

	@Test
	@DisplayName("a code works once")
	void singleUse() {
		LoginCodeService service = service("owner@example.com", 5);
		String code = service.generate(request("owner@example.com")).getTokenValue();

		assertThat(service.consume(token(code))).isNotNull()
				.satisfies(consumed -> assertThat(consumed.getUsername()).isEqualTo("owner@example.com"));
		assertThat(service.consume(token(code))).isNull();
	}

	@Test
	@DisplayName("an expired code is refused, even if right")
	void expiry() {
		LoginCodeService service = service("owner@example.com", 5);
		String code = service.generate(request("owner@example.com")).getTokenValue();
		this.clock.advance(Duration.ofMinutes(5));

		assertThat(service.consume(token(code))).isNull();
	}

	@Test
	@DisplayName("five wrong tries kill the code")
	void attempts() {
		LoginCodeService service = service("owner@example.com", 5);
		String code = service.generate(request("owner@example.com")).getTokenValue();
		String wrong = code.equals("000000") ? "111111" : "000000";
		for (int attempt = 0; attempt < 5; attempt++) {
			assertThat(service.consume(token(wrong))).isNull();
		}

		assertThat(service.consume(token(code))).isNull();
	}

	@Test
	@DisplayName("the hourly limit stops issuing, and the hour passing lifts it")
	void hourlyLimit() {
		LoginCodeService service = service("owner@example.com", 2);
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.ISSUED);
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.ISSUED);
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.LIMITED);

		this.clock.advance(Duration.ofMinutes(61));
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.ISSUED);
	}

	private static GenerateOneTimeTokenRequest request(String address) {
		return new GenerateOneTimeTokenRequest(address, Duration.ofMinutes(5));
	}

	private static OneTimeTokenAuthenticationToken token(String code) {
		return new OneTimeTokenAuthenticationToken(code);
	}

	/** A repository whose one document is held in a field; Mockito, per the no-fakes rule. */
	private LoginCodeRepository storing() {
		LoginCodeRepository repository = mock(LoginCodeRepository.class);
		doAnswer(call -> {
			this.stored.set(call.getArgument(0));
			return call.getArgument(0);
		}).when(repository).save(any());
		when(repository.findById(anyString())).thenAnswer(call -> Optional.ofNullable(this.stored.get())
				.filter(code -> code.username().equals(call.getArgument(0))));
		doAnswer(call -> {
			this.stored.set(null);
			return null;
		}).when(repository).deleteById(anyString());
		return repository;
	}

	private static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration by) {
			this.now = this.now.plus(by);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.now;
		}
	}

	@Test
	@DisplayName("strangers are never counted, so no number of them spends the owner's hour")
	void strangersDoNotSpendTheOwnersHour() {
		LoginCodeService service = service("owner@example.com", 1);

		for (int i = 0; i < 20; i++) {
			assertThat(service.generate(request("stranger" + i + "@example.com")).outcome())
					.isEqualTo(Outcome.NOT_ALLOWED);
		}
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.ISSUED);
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.LIMITED);
	}

	@Test
	@DisplayName("an address longer than any email address is refused before anything is kept for it")
	void overlongAddressIsNotCounted() {
		LoginCodeService service = service("owner@example.com", 1);

		assertThat(service.generate(request("x".repeat(300) + "@example.com")).outcome())
				.isEqualTo(Outcome.NOT_ALLOWED);
		assertThat(service.generate(request("owner@example.com")).outcome()).isEqualTo(Outcome.ISSUED);
	}

	@Test
	@DisplayName("a code is sent only if it is the one stored, so a code that failed to store is not")
	void holdsOnlyTheStoredCode() {
		LoginCodeService service = service("owner@example.com", 5);
		String code = service.generate(request("owner@example.com")).getTokenValue();

		assertThat(service.holds("owner@example.com", code)).isTrue();
		assertThat(service.holds("owner@example.com", code.equals("000000") ? "111111" : "000000")).isFalse();
		assertThat(service.holds("stranger@example.com", code)).isFalse();
	}
}
