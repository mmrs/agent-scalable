package capital.scalable.agent.mcp;

import java.util.Locale;
import java.util.Objects;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.service.IngestService;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Service;

/**
 * Asks for one dataset to be read from the broker now. Read-only, like every ingest, and coalesced:
 * a read within the floor, or while one runs, or during a rate-limit cool-off, returns what is
 * stored with the reason. No tool here places, cancels or changes an order.
 */
@RequiredArgsConstructor
@Service
public class IngestTools {

	private final IngestService ingest;

	/**
	 * @param read whether the broker was read for this request
	 * @param note why it was or was not
	 * @param lastSuccess when the stored copy was last read from the broker, ISO-8601, or null
	 */
	public record Refreshed(String dataset, boolean read, String note, String lastSuccess) {
	}

	@McpTool(name = "ingest_refresh",
			description = "Reads one dataset from the broker now and stores it: SNAPSHOT (holdings, "
					+ "watchlist, total, cash), SESSION (the session's mode) or TRANSACTIONS (trades, "
					+ "cash movements, income). Read-only. A request within the dataset's minimum "
					+ "interval, while a read is running, or while the broker is rate-limiting returns "
					+ "the stored copy and says why nothing was read. Every other tool answers from "
					+ "what is stored, so use this only when the user asks for fresher data.")
	public Refreshed refresh(
			@McpToolParam(description = "SNAPSHOT, SESSION or TRANSACTIONS") String dataset) {
		IngestDataset wanted;
		try {
			wanted = IngestDataset.valueOf(Objects.toString(dataset, "").strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("dataset must be SNAPSHOT, SESSION or TRANSACTIONS");
		}
		IngestService.Outcome outcome = this.ingest.refresh(wanted);
		return new Refreshed(wanted.name(), outcome.read(), outcome.note(),
				Objects.isNull(outcome.lastSuccess()) ? null : outcome.lastSuccess().toString());
	}
}
