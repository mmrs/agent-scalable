package capital.scalable.agent.config;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A value worked out from a settings record, worked out again only when the record changes.
 *
 * <p>A sync replaces a changed record with a new instance, so identity is enough to notice; a
 * reader that compiled something from the settings at startup keeps it current this way.
 */
public final class Recomputed<R, T> {

	private final Supplier<R> source;

	private final Function<R, T> derive;

	private R from;

	private T value;

	public Recomputed(Supplier<R> source, Function<R, T> derive) {
		this.source = source;
		this.derive = derive;
	}

	public synchronized T get() {
		R now = this.source.get();
		if (now != this.from) {
			this.value = this.derive.apply(now);
			this.from = now;
		}
		return this.value;
	}
}
