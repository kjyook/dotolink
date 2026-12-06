package com.pinpop.extraction.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

/** Captures raw messages, raw arguments and throwable proxies before formatting. */
public final class CapturedPipelineLogs implements AutoCloseable {
	public static final String SHORTCODE = "R7ForbidCode99";
	public static final String URL = "https://www.instagram.com/p/" + SHORTCODE + "/";
	public static final String[] FORBIDDEN = {
			URL, SHORTCODE, "R7ForbidRun99", "R7ForbidDataset99", "R7ForbidStore99", "R7ForbidQueue99", "R7_FORBIDDEN_CAPTION", "R7_FORBIDDEN_EVIDENCE",
			"R7_FORBIDDEN_QUERY", "R7_FORBIDDEN_PLACE", "R7_FORBIDDEN_PROMPT",
			"R7_FORBIDDEN_SCHEMA", "R7_FORBIDDEN_PROVIDER_BODY", "R7_FORBIDDEN_PROVIDER_MESSAGE",
			"R7_FORBIDDEN_PROVIDER_ID", "R7_FORBIDDEN_CREDENTIAL", "R7_FORBIDDEN_PROOF",
			"R7_FORBIDDEN_PRINCIPAL", "R7_FORBIDDEN_REASON", "R7_FORBIDDEN_FIELD",
			"R7_FORBIDDEN_COOKIE", "R7_FORBIDDEN_STACK", "LOCAL_PIPELINE_DIAGNOSTIC"
	};
	private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
	private final List<Binding> bindings = new ArrayList<>();
	private final List<JulBinding> julBindings = new ArrayList<>();
	private final List<java.util.logging.LogRecord> julEvents = new java.util.concurrent.CopyOnWriteArrayList<>();
	private final java.util.logging.Handler julHandler = new java.util.logging.Handler() {
		@Override public void publish(java.util.logging.LogRecord record) { julEvents.add(record); }
		@Override public void flush() { }
		@Override public void close() { }
	};

	public CapturedPipelineLogs(Class<?>... types) {
		this.appender.start();
		for (Class<?> type : types) {
			if (type.getName().equals("com.pinpop.placeresolution.api.PlaceCandidateResolutionV2Controller")) {
				var logger = java.util.logging.Logger.getLogger(type.getName());
				this.julBindings.add(new JulBinding(logger, logger.getLevel(), logger.getUseParentHandlers()));
				logger.setUseParentHandlers(false);
				logger.setLevel(java.util.logging.Level.INFO);
				logger.addHandler(this.julHandler);
				continue;
			}
			Logger logger = (Logger) LoggerFactory.getLogger(type);
			this.bindings.add(new Binding(logger, logger.getLevel()));
			logger.setLevel(Level.INFO);
			logger.addAppender(this.appender);
		}
	}

	public List<Event> events() {
		var result = new ArrayList<Event>();
		for (ILoggingEvent event : this.appender.list) {
			assertThat(event.getLevel()).isEqualTo(Level.INFO);
			result.add(new Event(event.getMessage(), event.getFormattedMessage(),
					event.getArgumentArray(), event.getThrowableProxy()));
		}
		for (var event : this.julEvents) {
			assertThat(event.getLevel()).isEqualTo(java.util.logging.Level.INFO);
			result.add(new Event(event.getMessage(), java.text.MessageFormat.format(event.getMessage(),
					event.getParameters()), event.getParameters(), event.getThrown()));
		}
		return List.copyOf(result);
	}

	public List<String> messages() {
		return events().stream().map(Event::formattedMessage).toList();
	}

	public void assertSafe() {
		assertThat(events()).isNotEmpty();
		for (Event event : events()) {
			assertThat(event.message()).doesNotContain(FORBIDDEN);
			assertThat(event.formattedMessage()).doesNotContain(FORBIDDEN);
			assertThat(event.throwable()).isNull();
			for (Object argument : event.arguments()) {
				assertThat(argument == null || argument instanceof Enum<?> || argument instanceof Number)
						.as("only closed enums/numbers may be passed to the logger").isTrue();
				assertThat(String.valueOf(argument)).doesNotContain(FORBIDDEN);
			}
		}
	}

	@Override
	public void close() {
		for (Binding binding : this.bindings) {
			binding.logger().detachAppender(this.appender);
			binding.logger().setLevel(binding.level());
		}
		for (var binding : this.julBindings) {
			binding.logger().removeHandler(this.julHandler);
			binding.logger().setLevel(binding.level());
			binding.logger().setUseParentHandlers(binding.parentHandlers());
		}
		this.appender.stop();
	}

	public record Event(String message, String formattedMessage, Object[] arguments, Object throwable) { }
	private record JulBinding(java.util.logging.Logger logger, java.util.logging.Level level, boolean parentHandlers) { }
	private record Binding(Logger logger, Level level) { }
}
