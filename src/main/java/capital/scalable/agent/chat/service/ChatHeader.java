package capital.scalable.agent.chat.service;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.client.TelegramMarkup;

/**
 * The block every reply opens with — one labelled fact per line, then a rule.
 *
 * <pre>
 * 🔐 &lt;b&gt;CLI session:&lt;/b&gt; READ-ONLY ✅
 * 🤖 &lt;b&gt;Agent mode:&lt;/b&gt; MONITOR — suggests, never trades
 * 🧠 &lt;b&gt;Model:&lt;/b&gt; Haiku 4.5
 * ──────────────
 * </pre>
 *
 * <p>Two separate lines rather than one badge, because the session mode and the agent mode answer
 * different questions and a merged badge lets one stand in for the other. The session line is what
 * the broker actually reported: {@code UNKNOWN} appears when the check failed, and never
 * {@code READ-ONLY}, which would claim a guarantee nobody verified.
 */
public final class ChatHeader {

	/** Always MONITOR. This server has no route that could place an order. */
	private static final String AGENT_MODE = "MONITOR — suggests, never trades";

	private ChatHeader() {
	}

	public static String render(SessionMode session, String model, boolean fixtures) {
		StringBuilder header = new StringBuilder()
				.append("🔐 <b>CLI session:</b> ").append(session.label())
				.append(' ').append(symbol(session)).append('\n')
				.append("🤖 <b>Agent mode:</b> ").append(AGENT_MODE).append('\n')
				.append("🧠 <b>Model:</b> ").append(escape(TelegramMarkup.modelLabel(model)));
		if (fixtures) {
			header.append('\n').append("🧪 <b>Data:</b> fixtures — not live");
		}
		return header.append('\n').append(TelegramMarkup.RULE).toString();
	}

	private static String symbol(SessionMode session) {
		return switch (session) {
			case READ_ONLY -> "✅";
			case READ_WRITE, UNKNOWN -> "⚠️";
			default -> "⛔";
		};
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
