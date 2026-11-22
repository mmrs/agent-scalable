package capital.scalable.agent.config.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One change to a setting, as the sync engine saw it arrive.
 *
 * <p>Config history used to be git's; this is where it lives now. No TTL: a change months old is
 * exactly what a puzzling alert sends someone looking for.
 *
 * @param source how the change arrived: {@code console} for a confirmed console change,
 *     {@code sync} for anything else a re-read found
 */
@Document(SettingAuditEntity.COLLECTION)
public record SettingAuditEntity(

		@Id String id,

		@Indexed(name = "settings_audit_key")
		String key,

		Object oldValue,

		Object newValue,

		@Indexed(name = "settings_audit_at")
		Instant at,

		String source) {

	public static final String COLLECTION = "settings_audit";
}
