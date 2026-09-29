package capital.scalable.agent.chat.service;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.chat.client.TelegramMarkup;

/**
 * The block every reply opens with — the checked facts, then a rule.
 *
 * <pre>
 * 🔐 &lt;b&gt;READ-ONLY&lt;/b&gt; ✅ · 🤖 MONITOR
 * 🧠 &lt;b&gt;Model:&lt;/b&gt; Haiku 4.5 · claude
 * ────────────────
 * </pre>
 *
 * <p>The two modes share a line but stay two facts: they answer different questions, and one
 * merged badge would let either stand in for the other. Labels and the "never trades" gloss are
 * dropped so the line fits a phone screen unwrapped — 25 columns, not 53.
 *
 * <p>The session half is what the broker reported: {@code UNKNOWN} where the check failed, never
 * an unverified {@code READ-ONLY}.
 */
public final class ChatHeaderService {

	/** Always MONITOR. This server has no route that could place an order. */
	private static final String AGENT_MODE = "MONITOR";

	private ChatHeaderService() {
	}

	public static String render(SessionMode session, String provider, String model,
			boolean fixtures) {
		StringBuilder header = new StringBuilder(modeLine(session)).append('\n')
				.append("🧠 <b>Model:</b> ").append(escape(TelegramMarkup.modelLabel(model)))
				.append(" · ").append(escape(provider));
		if (fixtures) {
			header.append('\n').append("🧪 <b>Data:</b> fixtures — not live");
		}
		return header.append('\n').append(TelegramMarkup.RULE).toString();
	}

	/**
	 * The session and agent mode as one line, Telegram HTML. Shared with the deploy notice, so the
	 * two places a phone reads the mode cannot come to spell it differently.
	 */
	public static String modeLine(SessionMode session) {
		return "🔐 <b>" + escape(session.label()) + "</b> " + symbol(session) + " · 🤖 " + AGENT_MODE;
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
