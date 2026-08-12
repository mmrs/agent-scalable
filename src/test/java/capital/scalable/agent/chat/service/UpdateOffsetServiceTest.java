package capital.scalable.agent.chat.service;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Telegram redelivers until acknowledged, so the offset is the only thing stopping a question
 * being answered twice — or a week of old ones being answered at once.
 */
class UpdateOffsetServiceTest {

	@Nested
	@DisplayName("moving forward")
	class Forward {

		@Test
		@DisplayName("acknowledging an update advances past it")
		void advances() {
			UpdateOffsetService offset = UpdateOffsetService.fresh();

			assertThat(offset.acknowledge(100)).contains(101L);
			assertThat(offset.value()).isEqualTo(101);
		}

		@Test
		@DisplayName("a later update advances further")
		void advancesAgain() {
			UpdateOffsetService offset = UpdateOffsetService.at(101);
			offset.acknowledge(105);

			assertThat(offset.value()).isEqualTo(106);
		}
	}

	@Nested
	@DisplayName("never rewinding")
	class NeverRewinds {

		@Test
		@DisplayName("an already-handled update does not move the offset back")
		void staleIsIgnored() {
			// Rewinding replays everything between the stale value and the true position.
			UpdateOffsetService offset = UpdateOffsetService.at(200);

			assertThat(offset.acknowledge(150)).isEmpty();
			assertThat(offset.value()).isEqualTo(200);
		}

		@Test
		@DisplayName("out-of-order acknowledgements leave the offset at the highest seen")
		void outOfOrderIsSafe() {
			UpdateOffsetService offset = UpdateOffsetService.fresh();
			for (long id : new long[] { 10, 30, 20, 25, 15 }) {
				offset.acknowledge(id);
			}
			assertThat(offset.value()).isEqualTo(31);
		}

		@Test
		@DisplayName("acknowledging the same update twice is harmless")
		void duplicateIsHarmless() {
			UpdateOffsetService offset = UpdateOffsetService.fresh();
			offset.acknowledge(50);

			assertThat(offset.acknowledge(50)).isEmpty();
			assertThat(offset.value()).isEqualTo(51);
		}

		@Test
		@DisplayName("an update below the offset is not new")
		void alreadySeenIsNotNew() {
			UpdateOffsetService offset = UpdateOffsetService.at(100);

			assertThat(offset.isNew(99)).isFalse();
			assertThat(offset.isNew(100)).isTrue();
		}
	}

	@Nested
	@DisplayName("recovering from an unusable stored offset")
	class Recovery {

		@Test
		@DisplayName("the backlog is skipped, not replayed")
		void skipsBacklog() {
			// Losing an unanswered question is a nuisance. Answering a week of old ones at once
			// is a malfunction the user cannot stop.
			UpdateOffsetService offset = UpdateOffsetService.skippingBacklog(List.of(877L, 880L, 879L));

			assertThat(offset.value()).isEqualTo(881);
			assertThat(offset.isNew(880)).isFalse();
		}

		@Test
		@DisplayName("an empty backlog starts from the beginning")
		void emptyBacklog() {
			assertThat(UpdateOffsetService.skippingBacklog(List.of()).value()).isZero();
		}

		@Test
		@DisplayName("a negative stored offset is clamped rather than trusted")
		void negativeIsClamped() {
			assertThat(UpdateOffsetService.at(-5).value()).isZero();
		}
	}
}
