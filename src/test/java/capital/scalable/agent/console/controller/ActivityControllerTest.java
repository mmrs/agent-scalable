package capital.scalable.agent.console.controller;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the Activity page's page buttons stay one row however long the history")
class ActivityControllerTest {

	@Test
	@DisplayName("a few pages are all shown; many show the ends and two either side, with gaps")
	void pageNumbers() {
		assertThat(ActivityController.pageNumbers(0, 3)).containsExactly(0, 1, 2);
		assertThat(ActivityController.pageNumbers(10, 51))
				.containsExactly(0, -1, 8, 9, 10, 11, 12, -1, 50);
		assertThat(ActivityController.pageNumbers(0, 51)).isEqualTo(List.of(0, 1, 2, -1, 50));
	}
}
