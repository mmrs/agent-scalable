package capital.scalable.agent.mcp;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.config.AgentProperties;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.service.InstrumentTableService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Changing what the agent knows about one instrument: its mute, its thresholds, its market-data
 * symbol.
 *
 * <p>The one write path this server has, and the reason it exists: without it a mute means editing
 * a file inside the packaged jar and restarting, on each machine separately, and {@code /instruct}
 * could not do it from chat at all, since the headless CLI the bot runs has no write tool.
 *
 * <p>Rule 4 is upheld structurally rather than by a check. Four field names are writable and all are
 * per-instrument; there is no path from here to {@code agent.security.*}, {@code agent.broker.*}, the
 * command guard's lists, or the global thresholds. A sentence in chat can silence one holding only.
 */
@RequiredArgsConstructor
@Service
public class InstrumentTools {

	private final InstrumentRepository instruments;

	private final InstrumentTableService table;

	private final Clock clock;

	private final ActivityService activity;

	/**
	 * @param changed the fields this call moved, each with the value it moved from
	 * @param version what to pass back as {@code expectedVersion} to make the next change safely
	 */
	public record OverrideApplied(String isin, String name, boolean muted, BigDecimal sellProfitPct,
			BigDecimal buyDipPct, String researchSymbol, Long version, List<String> changed,
			String reason) {
	}

	@McpTool(name = "instrument_override",
			description = "Mute or unmute one holding or watched name, give it its own sell/buy "
					+ "threshold or return it to the global one, or correct the symbol its earnings and news are looked up under. "
					+ "Stored, so it applies on every machine and needs no restart. Takes effect on "
					+ "the next monitor cycle. Cannot change global thresholds or any safety "
					+ "setting — those are edited by hand, deliberately.")
	public OverrideApplied setInstrumentOverride(
			@McpToolParam(description = "The instrument's ISIN, as portfolio_status reports it")
			String isin,

			@McpToolParam(description = "true silences it: it still gets a verdict and still appears "
					+ "in the brief, marked muted, but never alerts", required = false)
			Boolean muted,

			@McpToolParam(description = "Percent up against average cost before this one is a SELL, "
					+ "overriding the global line", required = false)
			BigDecimal sellProfitPct,

			@McpToolParam(description = "Percent down against average cost before this one is a BUY, "
					+ "negative, overriding the global line", required = false)
			BigDecimal buyDipPct,

			@McpToolParam(description = "The symbol the market-data provider knows it by, when the "
					+ "broker's ticker is absent or wrong", required = false)
			String financeSymbol,

			@McpToolParam(description = "What the user actually said. Stored with the change.")
			String reason,

			@McpToolParam(description = "The version last reported for this instrument. Pass it to be "
					+ "told when the other machine changed the same row in between.",
					required = false)
			Long expectedVersion,

			@McpToolParam(description = "true removes this one's own sell and buy lines, so it follows "
					+ "the global ones again", required = false)
			Boolean useGlobalLines) {

		String key = requireIsin(isin);
		String why = requireReason(reason);

		if (Objects.nonNull(sellProfitPct) && sellProfitPct.signum() < 0) {
			throw new IllegalArgumentException("sellProfitPct is the gain a SELL starts at, so it is zero or "
					+ "more. Nothing was changed.");
		}
		if (Objects.nonNull(buyDipPct) && buyDipPct.signum() >= 0) {
			throw new IllegalArgumentException("buyDipPct is the loss a BUY starts at, so it is below zero, "
					+ "such as -10. Nothing was changed.");
		}

		boolean global = Boolean.TRUE.equals(useGlobalLines);
		if (global && (Objects.nonNull(sellProfitPct) || Objects.nonNull(buyDipPct))) {
			throw new IllegalArgumentException("useGlobalLines removes this instrument's own lines, so it cannot "
					+ "come with a new one. Nothing was changed.");
		}

		InstrumentEntity current = this.instruments.find(key).orElse(null);
		List<InstrumentEntity.Change> changes = new ArrayList<>();
		Instant now = Instant.now(this.clock);

		if (Objects.nonNull(muted)) {
			changes.add(change(now, why, "muted", text(Objects.isNull(current) ? null : current.muted()),
					muted.toString()));
		}
		if (Objects.nonNull(sellProfitPct) || global) {
			changes.add(change(now, why, "verdictSellProfitPct",
					text(Objects.isNull(current) ? null : current.verdictSellProfitPct()),
					global ? null : sellProfitPct.toPlainString()));
		}
		if (Objects.nonNull(buyDipPct) || global) {
			changes.add(change(now, why, "verdictBuyDipPct",
					text(Objects.isNull(current) ? null : current.verdictBuyDipPct()),
					global ? null : buyDipPct.toPlainString()));
		}
		if (Objects.nonNull(financeSymbol)) {
			changes.add(change(now, why, "financeSymbol",
					Objects.isNull(current) ? null : current.financeSymbol(), financeSymbol.strip()));
		}

		if (changes.isEmpty()) {
			throw new IllegalArgumentException("Nothing to change: name at least one of muted, "
					+ "sellProfitPct, buyDipPct, financeSymbol or useGlobalLines. Nothing was changed.");
		}

		InstrumentEntity stored = this.instruments.apply(key, changes, expectedVersion);

		// Visible now rather than at the next TTL tick, so the caller can state the effect it had
		// instead of promising one.
		this.table.refresh();

		AgentProperties.InstrumentProperties effective = this.table.forIsin(key);
		this.activity.record(Kind.OVERRIDE_CHANGED, effective.name() + " (" + key + "): "
				+ changes.stream().map(change -> change.field() + " " + Objects.toString(change.from(), "–") + " → "
						+ Objects.toString(change.to(), "the global line"))
				.collect(Collectors.joining("; ")) + " — “" + why + "”", "agent · instruct");
		return new OverrideApplied(key, effective.name(), effective.isMuted(),
				effective.verdictSellProfitPct(), effective.verdictBuyDipPct(),
				blankToNull(effective.financeSymbol()), stored.version(),
				changes.stream().map(InstrumentEntity.Change::field).toList(), why);
	}

	private static InstrumentEntity.Change change(Instant at, String reason, String field,
			String from, String to) {
		return new InstrumentEntity.Change(at, "instruct", reason, field, from, to);
	}

	/**
	 * ISINs are 12 characters. Checked because a model that sends a company name here would otherwise
	 * create a row keyed on "Apple" that nothing ever reads, and report success.
	 */
	private static String requireIsin(String isin) {
		String trimmed = StringUtils.hasText(isin) ? isin.strip().toUpperCase(Locale.ROOT) : "";
		if (!trimmed.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) {
			throw new IllegalArgumentException(("'%s' is not an ISIN. Use the isin field from "
					+ "portfolio_status, not a name or a ticker. Nothing was changed.")
					.formatted(isin));
		}
		return trimmed;
	}

	/** A mute with nothing saying why is indistinguishable later from a rule that stopped working. */
	private static String requireReason(String reason) {
		if (!StringUtils.hasText(reason)) {
			throw new IllegalArgumentException("A reason is required: it is what a later brief cites "
					+ "when this instrument behaves differently. Nothing was changed.");
		}
		return reason.strip();
	}

	private static String text(Object value) {
		return Objects.isNull(value) ? null : value.toString();
	}

	private static String blankToNull(String value) {
		return StringUtils.hasText(value) ? value : null;
	}
}
