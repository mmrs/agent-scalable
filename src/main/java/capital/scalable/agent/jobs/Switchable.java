package capital.scalable.agent.jobs;

/** A trigger whose job can be switched off while its timer runs on, so the Jobs page can tell. */
public interface Switchable {

	boolean enabled();
}
