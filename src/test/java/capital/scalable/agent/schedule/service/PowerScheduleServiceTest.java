package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.chat.service.AlertTextService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.config.PowerProperties;
import capital.scalable.agent.platform.Platform;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;
import capital.scalable.agent.platform.service.PowerSourceService;
import capital.scalable.agent.platform.service.DesktopNotifierService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tick, end to end: a reading becomes a message on the phone, or it does not.
 *
 * <p>{@code PowerHealthServiceTest} covers when something is worth saying. This covers that what
 * it decides actually leaves the building — the failure a state machine alone cannot show.
 */
class PowerScheduleServiceTest {

	private static final String CHAT = "4242";

	private static final Instant T0 = Instant.parse("2026-09-10T08:00:00Z");

	/** A clock the test moves by hand; production gets the UTC bean. */
	private static final class TestClock extends Clock {

		private Instant now = T0;

		@Override
		public Instant instant() {
			return this.now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		private void advance(int minutes) {
			this.now = this.now.plus(Duration.ofMinutes(minutes));
		}
	}

	private static class Recording extends TelegramClient {

		private final List<String> sent = new ArrayList<>();

		private Recording() {
			super("test-token", Duration.ofSeconds(1));
		}

		@Override
		public boolean isConfigured() {
			return true;
		}

		@Override
		public List<Long> send(String chatId, String text, String parseMode) {
			this.sent.add(text);
			return List.of(1L);
		}
	}

	/** A source the test drives, standing in for the host's sysfs. */
	private static final class FakeSource extends PowerSourceService {

		private PowerReading reading = new PowerReading(PowerSource.MAINS, 100);

		private FakeSource() {
			super(Platform.UNKNOWN, properties());
		}

		@Override
		public PowerReading read() {
			return this.reading;
		}
	}

	private static PowerProperties properties() {
		return new PowerProperties(Duration.ofSeconds(15), Duration.ofMinutes(5),
				Duration.ofSeconds(5), Duration.ofMinutes(15));
	}

	private static AlertDeliveryService deliveryTo(Recording telegram, String chatId) {
		return new AlertDeliveryService(telegram, new ChatAuthorisationService(CHAT),
				new AlertTextService(), chatId, "EUR",
				new DesktopNotifierService(Platform.UNKNOWN, Duration.ofSeconds(1)));
	}

	@Test
	@DisplayName("five minutes on battery reaches the chat, once")
	void theWarningIsDelivered() {
		Recording telegram = new Recording();
		FakeSource source = new FakeSource();
		TestClock clock = new TestClock();
		PowerScheduleService watch = new PowerScheduleService(source, deliveryTo(telegram, CHAT),
				clock, properties());

		watch.tick();
		source.reading = new PowerReading(PowerSource.BATTERY, 78);
		watch.tick();
		clock.advance(4);
		watch.tick();
		assertThat(telegram.sent).as("nothing before the window").isEmpty();

		clock.advance(1);
		watch.tick();
		clock.advance(1);
		watch.tick();

		assertThat(telegram.sent).hasSize(1);
		assertThat(telegram.sent.get(0)).contains("ON BATTERY").contains("78%")
				.contains("15 minutes after losing main power");
	}

	@Test
	@DisplayName("the all-clear reaches the chat after a warning, and not otherwise")
	void theAllClearIsDelivered() {
		Recording telegram = new Recording();
		FakeSource source = new FakeSource();
		TestClock clock = new TestClock();
		PowerScheduleService watch = new PowerScheduleService(source, deliveryTo(telegram, CHAT),
				clock, properties());

		source.reading = new PowerReading(PowerSource.BATTERY, 78);
		watch.tick();
		clock.advance(5);
		watch.tick();
		source.reading = new PowerReading(PowerSource.MAINS, 79);
		clock.advance(2);
		watch.tick();

		assertThat(telegram.sent).hasSize(2);
		assertThat(telegram.sent.get(1)).contains("MAIN POWER RESTORED");
	}

	@Test
	@DisplayName("no power notice reaches a chat that is not the configured one")
	void nothingReachesAnUnauthorisedChat() {
		// The same property every pushed message has: alerts go to the configured chat or nowhere.
		Recording telegram = new Recording();
		FakeSource source = new FakeSource();
		TestClock clock = new TestClock();
		PowerScheduleService watch = new PowerScheduleService(source,
				deliveryTo(telegram, "9999"), clock, properties());

		source.reading = new PowerReading(PowerSource.BATTERY, 78);
		watch.tick();
		clock.advance(6);
		watch.tick();

		assertThat(telegram.sent).isEmpty();
	}

	@Test
	@DisplayName("the notice carries no euro amount or share count")
	void nothingPushedCarriesAnAmount() {
		Recording telegram = new Recording();
		FakeSource source = new FakeSource();
		TestClock clock = new TestClock();
		PowerScheduleService watch = new PowerScheduleService(source, deliveryTo(telegram, CHAT),
				clock, properties());

		source.reading = new PowerReading(PowerSource.BATTERY, 78);
		watch.tick();
		clock.advance(6);
		watch.tick();

		assertThat(telegram.sent).allSatisfy(text -> assertThat(text)
				.doesNotContain("€").doesNotContain(" shares"));
	}

	@Test
	@DisplayName("a warning that did not reach the chat is tried again, and an outage nobody heard of earns no all-clear")
	void anUndeliveredWarningIsOwedAgain() {
		List<String> delivered = new ArrayList<>();
		boolean[] up = { false };
		Recording telegram = new Recording() {
			@Override
			public List<Long> send(String chatId, String text, String parseMode) {
				if (!up[0]) {
					throw new IllegalStateException("Telegram unreachable");
				}
				delivered.add(text);
				return List.of(1L);
			}
		};
		FakeSource source = new FakeSource();
		TestClock clock = new TestClock();
		PowerScheduleService watch = new PowerScheduleService(source, deliveryTo(telegram, CHAT),
				clock, properties());

		source.reading = new PowerReading(PowerSource.BATTERY, 78);
		watch.tick();
		clock.advance(5);
		watch.tick();
		assertThat(delivered).as("Telegram down").isEmpty();

		up[0] = true;
		clock.advance(1);
		watch.tick();
		assertThat(delivered).singleElement().satisfies(text -> assertThat(text).contains("ON BATTERY"));

		up[0] = false;
		source.reading = new PowerReading(PowerSource.MAINS, 80);
		watch.tick();
		source.reading = new PowerReading(PowerSource.BATTERY, 79);
		watch.tick();
		clock.advance(6);
		watch.tick();
		source.reading = new PowerReading(PowerSource.MAINS, 81);
		up[0] = true;
		watch.tick();
		assertThat(delivered).as("the first outage's all-clear, still owed").hasSize(2);
		assertThat(delivered.get(1)).contains("MAIN POWER RESTORED");

		up[0] = false;
		source.reading = new PowerReading(PowerSource.BATTERY, 79);
		watch.tick();
		clock.advance(6);
		watch.tick();
		source.reading = new PowerReading(PowerSource.MAINS, 81);
		up[0] = true;
		watch.tick();
		assertThat(delivered).as("this warning never arrived, so no all-clear for it").hasSize(2);
	}
}
