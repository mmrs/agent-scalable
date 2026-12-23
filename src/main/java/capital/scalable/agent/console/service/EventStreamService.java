package capital.scalable.agent.console.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.ingest.model.DataStored;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Tells open console pages that a dataset was stored: its name and no figure, which the page then
 * reads as it always has.
 *
 * <p>Each line has a virtual thread and a queue of its own, so a phone that stopped reading holds up
 * neither the ingest that published nor another page.
 */
@Slf4j
@Service
public class EventStreamService {

	private static final String END = "";

	/** A page this far behind misses names, not data: any one of them makes it read everything. */
	private static final int WAITING = 16;

	private final Set<Line> lines = ConcurrentHashMap.newKeySet();

	private final ConsoleProperties.Events limits;

	private volatile boolean closing;

	public EventStreamService(ConsoleProperties properties) {
		this.limits = properties.events();
	}

	private static final class Line {

		private final BlockingQueue<String> names = new LinkedBlockingQueue<>(WAITING);

		private volatile boolean ended;

		private void end() {
			this.ended = true;
			this.names.offer(END);
		}
	}

	/**
	 * Answers the request with a line that stays open, or with 503 when there are too many.
	 *
	 * @param signedIn asked before every write, so a sign-in ended elsewhere ends its line too
	 */
	public void open(HttpServletRequest request, HttpServletResponse response, BooleanSupplier signedIn)
			throws IOException {
		if (this.closing || this.lines.size() >= this.limits.maxConnections()) {
			response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		}
		response.setContentType("text/event-stream");
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setHeader("Cache-Control", "no-store");
		Line line = new Line();
		// The servlet's own async, not SseEmitter: that one ends in a second dispatch through the
		// security chain, which refuses it when the sign-in is what ended.
		AsyncContext async = request.startAsync(request, response);
		async.setTimeout(0);
		async.addListener(new Ending(line));
		this.lines.add(line);
		try {
			write(response.getOutputStream(), "hello");
		}
		catch (IOException ex) {
			this.lines.remove(line);
			async.complete();
			return;
		}
		Thread.ofVirtual().name("console-events").start(() -> run(line, async, signedIn));
	}

	private void run(Line line, AsyncContext async, BooleanSupplier signedIn) {
		long until = System.nanoTime() + this.limits.lifetime().toNanos();
		try {
			OutputStream out = async.getResponse().getOutputStream();
			while (!line.ended && System.nanoTime() < until) {
				Duration beat = this.limits.heartbeat();
				String name = line.names.poll(beat.toMillis(), TimeUnit.MILLISECONDS);
				if (line.ended || !signedIn.getAsBoolean()) {
					break;
				}
				write(out, Objects.requireNonNullElse(name, "beat"));
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		catch (IOException | RuntimeException ex) {
			// A closed tab or a lost network is how most lines end.
			log.debug("Console event line ended: {}", ex.toString());
		}
		finally {
			this.lines.remove(line);
			try {
				async.complete();
			}
			catch (IllegalStateException ex) {
				log.debug("Console event line was already closed: {}", ex.toString());
			}
		}
	}

	private static void write(OutputStream out, String name) throws IOException {
		out.write(("event: " + name + "\ndata: " + name + "\n\n").getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	@EventListener
	public void stored(DataStored event) {
		this.lines.forEach(line -> line.names.offer(event.dataset().name().toLowerCase(Locale.ROOT)));
	}

	/** Before the web server stops: an open line would hold its graceful stop until it gave up. */
	@EventListener(ContextClosedEvent.class)
	public void closing() {
		this.closing = true;
		this.lines.forEach(Line::end);
	}

	/** Marks a line the container ended, so nothing is written to a response it has taken back. */
	private record Ending(Line line) implements AsyncListener {

		@Override
		public void onComplete(AsyncEvent event) {
			this.line.end();
		}

		@Override
		public void onTimeout(AsyncEvent event) {
			this.line.end();
		}

		@Override
		public void onError(AsyncEvent event) {
			this.line.end();
		}

		@Override
		public void onStartAsync(AsyncEvent event) {
			// Nothing starts it again.
		}
	}
}
