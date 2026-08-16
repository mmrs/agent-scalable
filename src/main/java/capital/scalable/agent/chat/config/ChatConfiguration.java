package capital.scalable.agent.chat.config;

import java.nio.file.Path;
import java.time.Clock;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.exception.BackendException;
import capital.scalable.agent.chat.repository.ChatAuditDocumentRepository;
import capital.scalable.agent.chat.repository.ChatAuditRepository;
import capital.scalable.agent.chat.repository.ChatOffsetDocumentRepository;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.repository.DiscardingChatAuditRepository;
import capital.scalable.agent.chat.repository.MongoChatAuditRepository;
import capital.scalable.agent.chat.repository.MongoChatOffsetRepository;
import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.chat.service.ChatPollerService;
import capital.scalable.agent.chat.service.ClaudeBackendService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.chat.service.ReplyExpiryService;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.usage.UsageRecorder;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * Wires the inbound chat bridge and runs it.
 *
 * <p>A thread in the server, where the previous system ran a separate process with its own pidfile.
 * That removes the failure where the monitor runs and the bot silently does not, and introduces one
 * where a dying thread takes the bridge with it — which {@link PollerSupervisorService} answers for.
 *
 * <p>The bridge starts only when it can actually work. An absent token or chat id is not an error
 * — it is the normal state on a machine that is not the one that owns alert delivery, and starting
 * a poller there would take the token away from the machine that is.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class ChatConfiguration {

	/**
	 * The queue position, in the database.
	 *
	 * <p>A fixture run reaches its own database rather than a memory of one, so it still cannot
	 * acknowledge questions nobody answered on the live account.
	 */
	@Bean
	ChatOffsetRepository chatOffsetRepository(ChatOffsetDocumentRepository documents) {
		return new MongoChatOffsetRepository(documents);
	}

	@Bean
	AnswerBackendService answerBackend(ChatProperties properties, UsageRecorder usage) {
		if ("claude".equalsIgnoreCase(properties.backend())) {
			return new ClaudeBackendService(properties, Path.of("").toAbsolutePath(), usage);
		}
		// Refuses rather than guesses. A local model without a read-only tool loop would answer
		// portfolio questions from its own head, which is the one thing rule 3 forbids.
		String name = properties.backend();
		return question -> {
			throw new BackendException("the \"" + name + "\" backend is not wired up; set "
					+ "agent.chat.backend to \"claude\".");
		};
	}

	/**
	 * Where the transcript goes: the collection, with the file behind it.
	 *
	 * <p>The file rather than an in-memory list, which would satisfy the interface and lose every
	 * record at exit — for an audit, the same as not recording.
	 *
	 * <p>No disk fallback. One briefly existed, writing to a local file when Atlas could not be
	 * reached — on an ephemeral filesystem that rescues a record from a database blip and loses it
	 * to the next restart.
	 *
	 * <p>{@code ChatAuditService} catches instead: the record is lost, never the answer.
	 */
	@Bean
	ChatAuditRepository chatAuditRepository(ChatAuditDocumentRepository documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			return new DiscardingChatAuditRepository();
		}
		return new MongoChatAuditRepository(documents);
	}

	@Bean
	ChatAuditService chatAudit(ChatAuditRepository records, ChatProperties properties, Clock clock) {
		return new ChatAuditService(records, properties.isAudited(),
				properties.backend(), properties.model(), properties.isRedacted(), clock);
	}

	@Bean
	ChatPollerService chatPoller(ChatProperties properties, TelegramClient telegram,
			AnswerBackendService backend, ChatOffsetRepository offsets, ChatAuditService audit, Clock clock,
			ObjectProvider<ScClient> client, ObjectProvider<SessionModeDetectorService> modes,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		return new ChatPollerService(properties, telegram, new ChatAuthorisationService(properties.id()), backend,
				offsets, audit,
				new ReplyExpiryService(telegram, properties.expireRepliesAfter(), clock),
				() -> detect(client, modes), FixtureRun.isFixtureRun(fixtures), clock);
	}

	private static SessionMode detect(ObjectProvider<ScClient> client,
			ObjectProvider<SessionModeDetectorService> modes) {
		ScClient broker = client.getIfAvailable();
		SessionModeDetectorService detector = modes.getIfAvailable();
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
	PollerSupervisorService pollerSupervisor(ChatProperties properties) {
		return new PollerSupervisorService(properties.errorBackoff(),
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
	ApplicationRunner chatPollerRunner(ChatPollerService poller, PollerSupervisorService supervisor,
			ChatProperties properties) {
		return args -> {
			if (!poller.isUsable()) {
				// The reason comes from the poller, which owns the condition. Kept here as a copy,
				// the two drifted apart the moment either grew a fourth check.
				log.info("Chat bridge off — {}.", poller.unusableReason());
				return;
			}
			Thread thread = new Thread(() -> loop(poller, supervisor), "chat-poller");
			thread.setDaemon(true);
			thread.start();
			log.info("Chat bridge up — backend={} model={} redact={}.", properties.backend(),
					properties.model(), properties.isRedacted());
		};
	}

	private static void loop(ChatPollerService poller, PollerSupervisorService supervisor) {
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

}
