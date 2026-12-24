package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.repository.InstrumentDocumentRepository;
import capital.scalable.agent.config.repository.MongoInstrumentRepository;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one tool that writes.
 *
 * <p>What is worth pinning is not that a field lands in a document — it is that the answer comes back
 * from the table rather than from the request, so a change that did not take effect cannot report
 * success, and that a change nobody explained cannot be made at all.
 */
class InstrumentToolsTest {
	private static final String DATABASE = "agent_instrument_tools_test";

	private static MongoTestSupport.Handle mongo;

	private static InstrumentRepository store;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		store = new MongoInstrumentRepository(
				mongo.repository(InstrumentDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void requireDatabase() {
		mongo.emptyDatabase();
	}


	private static final Clock CLOCK =
			Clock.fixed(Instant.parse("2026-08-11T09:00:00Z"), ZoneOffset.UTC);

	private static final String APPLE = "US0378331005";

	private final InstrumentRepository instruments = store;

	private final InstrumentTableService table =
			new InstrumentTableService(this.instruments, CLOCK, Duration.ofMinutes(30));

	private final ActivityService activity = mock(ActivityService.class);

	private final InstrumentTools tools = new InstrumentTools(this.instruments, this.table, CLOCK,
			this.activity);

	@Test
	@DisplayName("a mute is stored, with the sentence that asked for it")
	void muteIsStoredWithItsReason() {
		InstrumentTools.OverrideApplied applied = this.tools.setInstrumentOverride(APPLE, true, null,
				null, null, "stop telling me to sell Apple", null, null);

		assertThat(applied.muted()).isTrue();
		assertThat(applied.changed()).containsExactly("muted");
		assertThat(this.instruments.find(APPLE)).get().satisfies(stored -> {
			assertThat(stored.isMuted()).isTrue();
			assertThat(stored.createdReason()).isEqualTo("stop telling me to sell Apple");
			assertThat(stored.history()).singleElement()
					.extracting(InstrumentEntity.Change::by).isEqualTo("instruct");
		});
		verify(this.activity).record(eq(Kind.OVERRIDE_CHANGED),
				contains("muted – → true — “stop telling me to sell Apple”"), eq("agent · instruct"));
	}

	@Test
	@DisplayName("the change is visible without waiting for the refresh window")
	void changeIsVisibleImmediately() {
		// Otherwise the caller would have to promise an effect rather than state one — and the
		// refresh window is thirty seconds, which is long enough to report the old answer.
		this.tools.setInstrumentOverride(APPLE, null, new BigDecimal("25"), null, null,
				"only sell Apple above 25%", null, null);

		assertThat(this.table.forIsin(APPLE).verdictSellProfitPct()).isEqualByComparingTo("25");
	}

	@Test
	@DisplayName("the answer is read back from the table, not echoed from the request")
	void answerComesFromTheTable() {
		this.tools.setInstrumentOverride(APPLE, true, null, null, "AAPL", "mute it", null, null);

		InstrumentTools.OverrideApplied applied = this.tools.setInstrumentOverride(APPLE, false,
				null, null, null, "actually keep telling me", null, null);

		assertThat(applied.muted()).isFalse();
		assertThat(applied.researchSymbol())
				.as("a field this call did not name keeps the value the table holds")
				.isEqualTo("AAPL");
	}

	@Test
	@DisplayName("a change with no reason is refused")
	void reasonIsRequired() {
		assertThatThrownBy(() -> this.tools.setInstrumentOverride(APPLE, true, null, null, null,
				"  ", null, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("reason is required");
		assertThat(this.instruments.find(APPLE)).isEmpty();
	}

	@Test
	@DisplayName("a name or a ticker is refused rather than stored under a key nothing reads")
	void isinIsRequired() {
		for (String notAnIsin : new String[] { "Apple", "AAPL", "", "   ", null }) {
			assertThatThrownBy(() -> this.tools.setInstrumentOverride(notAnIsin, true, null, null,
					null, "mute it", null, null))
					.as("'%s'", notAnIsin)
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("is not an ISIN");
		}
		assertThat(this.instruments.all()).isEmpty();
	}

	@Test
	@DisplayName("a call that names no field says so instead of writing an empty change")
	void somethingMustChange() {
		assertThatThrownBy(() -> this.tools.setInstrumentOverride(APPLE, null, null, null, null,
				"do something", null, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Nothing to change");
	}

	@Test
	@DisplayName("a stale version is reported rather than overwriting the other machine")
	void concurrentEditIsReported() {
		InstrumentTools.OverrideApplied first = this.tools.setInstrumentOverride(APPLE, true, null,
				null, null, "mute it", null, null);
		this.tools.setInstrumentOverride(APPLE, false, null, null, null, "unmute it",
				first.version(), null);

		assertThatThrownBy(() -> this.tools.setInstrumentOverride(APPLE, true, null, null, null,
				"mute it again", first.version(), null))
				.isInstanceOf(InstrumentRepository.ConcurrentEditException.class)
				.hasMessageContaining("changed elsewhere");
	}

	@Test
	@DisplayName("no safety setting is reachable, because no field name for one exists")
	void cannotReachASafetySetting() {
		// Rule 4 by absence rather than by a check: the tool's signature admits four per-instrument
		// fields and taking two of them off, so there is no argument that could name a global threshold or a broker setting.
		assertThat(Arrays.stream(InstrumentTools.class.getMethods())
				.filter(method -> method.getName().equals("setInstrumentOverride"))
				.findFirst().orElseThrow().getParameterCount())
				.as("a new parameter here is a new thing chat can change — review it deliberately")
				.isEqualTo(8);
	}

	@Test
	@DisplayName("a buy line without its minus sign is refused, and a negative sell line too")
	void wrongSignIsRefused() {
		assertThatThrownBy(() -> this.tools.setInstrumentOverride(APPLE, null, null, new BigDecimal("10"),
				null, "buy at 10% down", null, null)).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("below zero");
		assertThatThrownBy(() -> this.tools.setInstrumentOverride(APPLE, null, new BigDecimal("-5"), null,
				null, "sell", null, null)).isInstanceOf(IllegalArgumentException.class);
		assertThat(this.instruments.find(APPLE)).isEmpty();
	}

	@Test
	@DisplayName("a holding's own lines can be taken off again, and then the global ones apply")
	void ownLinesCanBeRemoved() {
		this.tools.setInstrumentOverride(APPLE, null, new BigDecimal("25"), new BigDecimal("-15"), null,
				"only sell Apple above 25%", null, null);

		this.tools.setInstrumentOverride(APPLE, null, null, new BigDecimal("-15"), null,
				"the normal sell line, the same buy line", null, true);
		assertThat(this.table.forIsin(APPLE).verdictSellProfitPct()).isNull();
		assertThat(this.table.forIsin(APPLE).verdictBuyDipPct()).isEqualByComparingTo("-15");

		this.tools.setInstrumentOverride(APPLE, null, null, null, null, "the normal line again", null, true);

		assertThat(this.table.forIsin(APPLE).verdictSellProfitPct()).isNull();
		assertThat(this.table.forIsin(APPLE).verdictBuyDipPct()).isNull();
	}
}
