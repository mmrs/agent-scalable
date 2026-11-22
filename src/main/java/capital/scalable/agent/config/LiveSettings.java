package capital.scalable.agent.config;

/**
 * The settings that apply without a restart, read at the moment of use.
 *
 * <p>{@code SettingsService} is the implementation the application runs, and answers with whatever
 * the last sync loaded. {@link #of} is for a test that wants fixed values and no store behind them.
 *
 * <p>A key read through this seam at the moment of use is one whose change the agent honours on its
 * next use; it is listed in {@link SettingsCatalogue#LIVE} once a test has watched a reader do so.
 */
public interface LiveSettings {

	/** A settings record as last synced; read it at the moment of use and never keep it. */
	<T> T get(Class<T> type);

	/** The watchlist band and its switch. */
	AgentProperties.WatchProperties watch();

	/** The sell and buy lines and the re-alert ladders, as last synced. */
	VerdictProperties verdict();

	/** Fixed values, for a test with no store. */
	static LiveSettings of(AgentProperties properties, Object... records) {
		return new LiveSettings() {

			@Override
			public <T> T get(Class<T> type) {
				if (type.isInstance(properties)) {
					return type.cast(properties);
				}
				for (Object record : records) {
					if (type.isInstance(record)) {
						return type.cast(record);
					}
				}
				throw new IllegalArgumentException(type.getSimpleName() + " was not given to this test");
			}

			@Override
			public AgentProperties.WatchProperties watch() {
				return properties.watch();
			}

			@Override
			public VerdictProperties verdict() {
				return properties.verdict();
			}
		};
	}
}
