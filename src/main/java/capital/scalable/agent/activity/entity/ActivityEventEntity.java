package capital.scalable.agent.activity.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One thing that happened to the console's account, for the Activity page.
 *
 * <p>Settings changes stay in {@code settings_audit}; the page reads both. No TTL, like that
 * history. Never an address or a code: a device's name and what happened is all it holds.
 *
 * @param by who did it: {@code you} for the signed-in owner, {@code system} for the agent itself
 */
@Document(ActivityEventEntity.COLLECTION)
public record ActivityEventEntity(

		@Id String id,

		@Indexed(name = "activity_events_at")
		Instant at,

		@Indexed(name = "activity_events_kind")
		Kind kind,

		String summary,

		String by) {

	public static final String COLLECTION = "activity_events";

	/** What happened; the page groups them by {@link #category}. */
	public enum Kind {
		SIGNED_IN("🔐", "sign-ins"),
		SIGNED_OUT("🚪", "sign-ins"),
		SIGN_IN_ENDED("✂️", "sign-ins"),
		SIGNED_OUT_EVERYWHERE("🧹", "sign-ins"),
		NOTIFICATIONS_ON("🔔", "sign-ins"),
		NOTIFICATIONS_OFF("🔇", "sign-ins"),
		REPLAYED_TOKEN("🚨", "security"),
		CODES_SPENT("🚫", "security"),
		BROKER_SIGN_IN("🔑", "security"),
		BROKER_SIGN_IN_ENDED("🏁", "security"),
		OVERRIDE_CHANGED("🎯", "agent"),
		CHAT_PROVIDER("🤖", "agent"),
		REMINDER_SET("⏰", "agent"),
		REMINDER_STOPPED("🔕", "agent"),
		STARTED("🚀", "system"),
		RESTARTED("🔁", "system"),
		STOPPED("🛑", "system");

		private final String icon;

		private final String category;

		Kind(String icon, String category) {
			this.icon = icon;
			this.category = category;
		}

		public String icon() {
			return this.icon;
		}

		public String category() {
			return this.category;
		}
	}
}
