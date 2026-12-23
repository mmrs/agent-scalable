package capital.scalable.agent.console.controller;

/** What an action in the app answers: what was done, or why it was not. One of the two is empty. */
public record Answer(String said, String error) {

	static Answer done(String said) {
		return new Answer(said, "");
	}

	static Answer refused(String error) {
		return new Answer("", error);
	}
}
