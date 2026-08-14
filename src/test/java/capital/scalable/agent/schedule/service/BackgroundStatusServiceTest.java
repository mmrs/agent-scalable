package capital.scalable.agent.schedule.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.service.ChatBridgeStatusService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.market.client.FinanceClient;
import capital.scalable.agent.schedule.service.BackgroundStatusService.Component;
import capital.scalable.agent.schedule.service.EarningsScheduleService;

import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the status reading is allowed to claim.
 *
 * <p>Every case here is one where the previous version said something it could not know: a chat
 * bridge reported on whether a bean existed, a poller called healthy before it had run, and a key
 * string reported as though a request had succeeded.
 */
@DisplayName("background status")
class BackgroundStatusServiceTest {

	/** An ObjectProvider over one value, or none. */
	private static <T> ObjectProvider<T> provider(T value) {
		return new ObjectProvider<>() {
			@Override
			public T getObject() {
				return value;
			}

			@Override
			public T getIfAvailable() {
				return value;
			}
		};
	}

	private static TelegramClient telegram(boolean configured) {
		return new TelegramClient("token", Duration.ofSeconds(1)) {
			@Override
			public boolean isConfigured() {
				return configured;
			}
		};
	}

	private static ChatBridgeStatusService poller(boolean usable, String reason) {
		return new ChatBridgeStatusService() {
			@Override
			public boolean isUsable() {
				return usable;
			}

			@Override
			public String unusableReason() {
				return reason;
			}
		};
	}

	private static BackgroundStatusService service(Path reports, ChatBridgeStatusService chat,
			PollerSupervisorService supervisor, boolean hasKey) {
		return service(reports, chat, supervisor, hasKey, null);
	}

	/**
	 * @param earnings presence is all that is read — the schedule bean exists or it does not — so a
	 *     bare instance stands in for "scheduled" without building its five collaborators
	 */
	private static BackgroundStatusService service(Path reports, ChatBridgeStatusService chat,
			PollerSupervisorService supervisor, boolean hasKey, EarningsScheduleService earnings) {
		return new BackgroundStatusService(provider(supervisor), provider(chat), telegram(true),
				new FinanceClient(hasKey ? "key" : "", Duration.ofSeconds(1), Duration.ZERO),
				provider(earnings), reports, true);
	}

	private static EarningsScheduleService scheduled() {
		return new EarningsScheduleService(null, null, null, null, null);
	}

	private static Component named(List<Component> components, String name) {
		return components.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
	}

	@Test
	@DisplayName("chat that cannot run reports why, and is not called enabled")
	void chatOffReportsTheReason(@TempDir Path reports) {
		// The bug this pins: enabled came from bean presence, and the supervisor bean exists even
		// when the bridge is off, so chat read as enabled on a machine with no token at all.
		List<Component> components = service(reports,
				poller(false, "agent.chat.enabled is false"),
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2)), true)
				.components();

		Component chat = named(components, "chat");
		assertThat(chat.enabled()).isFalse();
		assertThat(chat.isOperational()).isFalse();
		assertThat(chat.detail()).isEqualTo("agent.chat.enabled is false");
	}

	@Test
	@DisplayName("a poller that has run nothing yet is running, not healthy")
	void freshPollerIsNotClaimedHealthy(@TempDir Path reports) {
		List<Component> components = service(reports, poller(true, ""),
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2)), true)
				.components();

		assertThat(named(components, "chat").detail())
				.isEqualTo("running; no poll cycle has completed yet");
	}

	@Test
	@DisplayName("a poll cycle that ran is reported as evidence")
	void acycleThatRanIsCounted(@TempDir Path reports) throws Exception {
		PollerSupervisorService supervisor =
				new PollerSupervisorService(Duration.ofSeconds(1), Duration.ofSeconds(2));
		supervisor.runOnce(() -> {
		});

		List<Component> components =
				service(reports, poller(true, ""), supervisor, true).components();

		assertThat(named(components, "chat").detail()).isEqualTo("healthy after 1 cycle(s)");
	}

	@Test
	@DisplayName("a market-data key claims only that it is set")
	void keySetIsNotSuccess(@TempDir Path reports) {
		// isAvailable() is a non-blank string and nothing more: no request has been made, and the
		// key may still be rejected or rate-limited.
		assertThat(named(service(reports, poller(true, ""), null, true).components(), "market-data")
				.detail())
				.contains("a key is set")
				.doesNotContain("configured");
	}

	@Test
	@DisplayName("reports are judged on whether the root can be written")
	void reportsNeedAWritableRoot(@TempDir Path reports) {
		assertThat(named(service(reports, poller(true, ""), null, true).components(), "reports")
				.isOperational()).isTrue();
		assertThat(named(service(reports.resolve("nope/deeper"), poller(true, ""), null, true)
				.components(), "reports").isOperational()).isFalse();
	}

	@Test
	@DisplayName("earnings scheduled without a market-data key is empty, and says so")
	void earningsWithoutAKey(@TempDir Path reports) {
		// Scheduled-and-blind sends "nothing today" every day, which reads exactly like a quiet week.
		Component earnings = named(service(reports, poller(true, ""), null, false, scheduled())
				.components(), "earnings");

		assertThat(earnings.detail()).contains("always empty");
		assertThat(earnings.isOperational()).as("scheduled but blind is not operational").isFalse();
	}

	@Test
	@DisplayName("earnings switched off is distinguished from earnings that cannot read")
	void earningsDisabledIsADifferentAnswer(@TempDir Path reports) {
		assertThat(named(service(reports, poller(true, ""), null, true).components(), "earnings")
				.detail()).contains("disabled by configuration");
	}
}
