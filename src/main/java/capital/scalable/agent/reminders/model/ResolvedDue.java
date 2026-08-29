package capital.scalable.agent.reminders.model;

import java.time.Instant;
import java.time.LocalDate;

/**
 * What a reminder's anchor currently points at.
 *
 * <p>Held for the length of one evaluation and never stored. Storing it is what this design exists
 * to avoid: a reporting date moves and a written-down due time goes quietly wrong, while an anchor
 * re-resolved every tick follows it for nothing.
 *
 * @param event the date the reminder is about — the reporting date, or the instant's own civil
 *     date. This is what "already spoken for" is keyed on, so one event yields one card.
 * @param dueAt the moment the reminder becomes owed
 */
public record ResolvedDue(LocalDate event, Instant dueAt) {
}
