package capital.scalable.agent.chat.config;

import java.nio.file.Path;
import java.time.Clock;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetector;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.repository.InMemoryChatOffset;
import capital.scalable.agent.chat.repository.MongoChatOffsetRepository;
import capital.scalable.agent.chat.service.AnswerBackend;
import capital.scalable.agent.chat.service.ChatAudit;
import capital.scalable.agent.chat.service.ChatAuthorisation;
import capital.scalable.agent.chat.service.ChatPoller;
import capital.scalable.agent.chat.service.ClaudeBackend;
import capital.scalable.agent.chat.service.PollerSupervisor;
import capital.scalable.agent.chat.service.ReplyExpiry;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.usage.UsageRecorder;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoOperations;

/**
 * Wires the inbound chat bridge and runs it.
 *
 * <p>Under the previous system this was a separate process with its own pidfile, started and
 * stopped by a subcommand. It is now a thread in the server, which removes the whole class of
 * failure where the monitor is running and the bot silently is not — but introduces one this
 * configuration has to answer for: a thread that dies takes the bridge with it and says nothing.
 * {@link PollerSupervisor} is what answers for it.
 *
 * <p>The bridge starts only when it can actually work. An absent token or chat id is not an error
 * — it is the normal state on a machine that is not the one that owns alert delivery, and starting
 * a poller there would take the token away from the machine that is.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class ChatConfiguration {

	@Bean
	ChatOffsetRepository chatOffsetRepository(ObjectProvider<MongoOperations> mongo,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (!fixtures.isBlank()) {
			// A fixture run must leave the real queue position exactly as it found it: writing a
			// live offset from a test would silently acknowledge questions nobody answered.
			return new InMemoryChatOffset();
		}
		MongoOperations operations = mongo.getIfAvailable();
		return operations == null ? new InMemoryChatOffset()
				: new MongoChatOffsetRepository(operations);
	}

	@Bean
	AnswerBackend answerBackend(ChatProperties properties, UsageRecorder usage) {
		if ("claude".equalsIgnoreCase(properties.backend())) {
			return new ClaudeBackend(properties, Path.of("").toAbsolutePath(), usage);
		}
		// Refuses rather than guesses. A local model without a read-only tool loop would answer
		// portfolio questions from its own head, which is the one thing rule 3 forbids.
		String name = properties.backend();
		return question -> {
			throw new BackendException("the \"" + name + "\" backend is not wired up; set "
					+ "agent.chat.backend to \"claude\".");
		};
	}

	@Bean
	ChatAudit chatAudit(ChatProperties properties, Clock clock) {
		return new ChatAudit(Path.of(properties.auditFile()), properties.isAudited(),
				properties.backend(), properties.model(), properties.isRedacted(), clock);
	}

	@Bean
	ChatPoller chatPoller(ChatProperties properties, TelegramClient telegram,
			AnswerBackend backend, ChatOffsetRepository offsets, ChatAudit audit, Clock clock,
			ObjectProvider<ScClient> client, ObjectProvider<SessionModeDetector> modes,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		return new ChatPoller(properties, telegram, new ChatAuthorisation(properties.id()), backend,
				offsets, audit,
				new ReplyExpiry(telegram, properties.expireRepliesAfter(), clock),
				() -> detect(client, modes), !fixtures.isBlank(), clock);
	}

	private static SessionMode detect(ObjectProvider<ScClient> client,
			ObjectProvider<SessionModeDetector> modes) {
		ScClient broker = client.getIfAvailable();
		SessionModeDetector detector = modes.getIfAvailable();
		if (broker == null || detector == null) {
			return SessionMode.UNKNOWN;
		}
		return detector.detect(broker).session();
	}

	/**
	 * The poller's supervisor, exposed so {@code get_background_status} can report on it.
	 *
	 * <p>Present whether or not the bridge runs — a caller asking whether the bot is working needs
	 * an answer in the case where it is not, and a missing bean is not one.
	 */
	@Bean
	PollerSupervisor pollerSupervisor(ChatProperties properties) {
		return new PollerSupervisor(properties.errorBackoff(),
				properties.errorBackoff().multipliedBy(60));
	}

	/**
	 * Runs the loop on its own thread.
	 *
	 * <p>A plain daemon thread rather than a scheduled task: {@code getUpdates} is a long poll that
	 * blocks for the whole window, so putting it on the shared scheduler would hold a pool thread
	 * the monitor also needs. Daemon, so shutdown is not held up by a poll waiting on Telegram.
	 */
	@Bean
	ApplicationRunner chatPollerRunner(ChatPoller poller, PollerSupervisor supervisor,
			ChatProperties properties) {
		return args -> {
			if (!poller.isUsable()) {
				log.info("Chat bridge off — {}.", why(properties));
				return;
			}
			Thread thread = new Thread(() -> loop(poller, supervisor), "chat-poller");
			thread.setDaemon(true);
			thread.start();
			log.info("Chat bridge up — backend={} model={} redact={}.", properties.backend(),
					properties.model(), properties.isRedacted());
		};
	}

	private static void loop(ChatPoller poller, PollerSupervisor supervisor) {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				if (!supervisor.runOnce(poller::runCycle)) {
					poller.reportPollFailure(supervisor.lastFailure());
					Thread.sleep(supervisor.backoff());
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	private static String why(ChatProperties properties) {
		if (!properties.isEnabled()) {
			return "agent.chat.enabled is false";
		}
		if (properties.token() == null || properties.token().isBlank()) {
			return "no bot token is configured";
		}
		return "no chat id is configured, so it would answer nobody";
	}
}
