package capital.scalable.agent.reminders.service;

import capital.scalable.agent.reminders.model.ReminderState;
import capital.scalable.agent.reminders.entity.ReminderEntity;
import org.springframework.dao.OptimisticLockingFailureException;
import capital.scalable.agent.reminders.model.ResolvedDue;
import java.util.Optional;
import java.time.LocalTime;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.reminders.model.AnchorKind;
import capital.scalable.agent.reminders.repository.ReminderRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("a reminder that could never fire is refused, not stored")
class ReminderServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-22T14:00:00Z");

	private final ReminderRepository reminders = mock(ReminderRepository.class);

	private final ReminderResolverService resolver = mock(ReminderResolverService.class);

	private final ReminderService service = new ReminderService(this.reminders,
			this.resolver, mock(ActivityService.class), Clock.fixed(NOW, ZoneOffset.UTC));

	@Test
	@DisplayName("a time already past is refused; a later one is kept")
	void pastInstantIsRefused() {
		when(this.reminders.save(any())).thenAnswer(call -> call.getArgument(0));

		assertThatThrownBy(() -> create(NOW.minus(Duration.ofHours(14))))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already passed");
		verify(this.reminders, never()).save(any());

		assertThat(create(NOW.plusSeconds(60)).at()).isEqualTo(NOW.plusSeconds(60));
	}

	private capital.scalable.agent.reminders.entity.ReminderEntity create(Instant at) {
		return this.service.create(null, "look at it", AnchorKind.AT, at, null, null, 1, "test");
	}

	@Test
	@DisplayName("an earnings reminder whose time for the coming report is gone is refused")
	void aLapsedLeadIsRefused() {
		ResolvedDue due = new ResolvedDue(LocalDate.of(2026, 12, 23), NOW.minus(Duration.ofHours(9)));
		when(this.resolver.resolve(any())).thenReturn(Optional.of(due));
		when(this.resolver.lapsed(due)).thenReturn(true);

		assertThatThrownBy(() -> this.service.create("US6792951054", "look", AnchorKind.BEFORE_EARNINGS,
				null, 1, LocalTime.of(8, 0), 1, "test"))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("2026-12-23");
		verify(this.reminders, never()).save(any());

		when(this.reminders.save(any())).thenAnswer(call -> call.getArgument(0));
		assertThat(this.service.create("US6792951054", "look", AnchorKind.BEFORE_EARNINGS, null, 1,
				LocalTime.of(8, 0), null, "test").lastMissedFor())
				.as("a repeating one is kept for the reports after it").isEqualTo(LocalDate.of(2026, 12, 23));
	}

	@Test
	@DisplayName("a stop that meets a delivery being saved is tried again, and recorded once it is stored")
	void aStopSurvivesTheTick() {
		when(this.reminders.save(any())).thenAnswer(call -> call.getArgument(0));
		ReminderEntity stored = create(NOW.plusSeconds(60));
		when(this.reminders.find("r1")).thenReturn(Optional.of(stored));
		when(this.reminders.save(any())).thenThrow(new OptimisticLockingFailureException("moved on"))
				.thenAnswer(call -> call.getArgument(0));

		assertThat(this.service.cancel("r1", "you").orElseThrow().state()).isEqualTo(ReminderState.CANCELLED);
		assertThat(this.service.cancel("unknown", "you")).isEmpty();
	}

	@Test
	@DisplayName("an earnings reminder takes an ISIN in any case, and refuses a ticker it could never match")
	void onlyAnIsinIsWaitedFor() {
		when(this.reminders.save(any())).thenAnswer(call -> call.getArgument(0));
		when(this.resolver.resolve(any())).thenReturn(Optional.empty());

		assertThat(this.service.create(" us6792951054", "look", AnchorKind.BEFORE_EARNINGS, null, 1,
				LocalTime.of(8, 0), null, "test").isin()).isEqualTo("US6792951054");
		assertThatThrownBy(() -> this.service.create("OKTA", "look", AnchorKind.BEFORE_EARNINGS, null, 1,
				LocalTime.of(8, 0), null, "test")).hasMessageContaining("not an ISIN");
	}
}
