package com.javaassistant.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.slf4j.Marker;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

/**
 * The model traffic log file, written with java.util.logging. LoggingChatModel writes each
 * exchange to it. When HTTP logging is on, the providers' LangChain4j HTTP logging is written to
 * it too, through {@link #httpLogger()}, so each HTTP request and response appears between the
 * matching "SENDING TO LLM" and "RECEIVED FROM LLM" lines.
 */
public final class ModelTrafficLog implements AutoCloseable {

    static final String QUOTES = "\"\"\"";
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Set only while a provider builds its model, so the provider can pick up the HTTP logger. */
    private static volatile ModelTrafficLog httpTarget;

    private final Path file;
    private final Logger logger;
    private final FileHandler handler;

    private ModelTrafficLog(Path file, Logger logger, FileHandler handler) {
        this.file = file;
        this.logger = logger;
        this.handler = handler;
    }

    /** Opens the log file for appending. The file and its folder are created if needed. */
    public static ModelTrafficLog open(Path logFile) throws IOException {
        Path absolute = logFile.toAbsolutePath().normalize();
        if (absolute.getParent() != null) {
            Files.createDirectories(absolute.getParent());
        }
        FileHandler handler = new FileHandler(absolute.toString(), true);
        handler.setEncoding("UTF-8");
        handler.setFormatter(new PlainFormatter());

        // A logger per file keeps runs that log to different files apart.
        Logger logger = Logger.getLogger(ModelTrafficLog.class.getName() + "." + absolute);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.INFO);
        for (var old : logger.getHandlers()) {
            logger.removeHandler(old);
            old.close();
        }
        logger.addHandler(handler);
        return new ModelTrafficLog(absolute, logger, handler);
    }

    public Path file() {
        return file;
    }

    /** Appends text to the log file, as it is. */
    public void write(String text) {
        logger.info(text);
    }

    /** An SLF4J logger that writes LangChain4j's HTTP request and response logging to this file. */
    public org.slf4j.Logger httpLogger() {
        return new HttpLogger(this);
    }

    /**
     * Makes this log the target of {@link #httpLoggerOrNull()} while a provider builds its model.
     * Pass null to clear it.
     */
    public static void setHttpTarget(ModelTrafficLog log) {
        httpTarget = log;
    }

    /** The HTTP logger for providers to use while building a model, or null when HTTP logging is off. */
    static org.slf4j.Logger httpLoggerOrNull() {
        ModelTrafficLog target = httpTarget;
        return target == null ? null : target.httpLogger();
    }

    @Override
    public void close() {
        if (httpTarget == this) {
            httpTarget = null;
        }
        handler.close();
        logger.removeHandler(handler);
    }

    static String now() {
        return LocalDateTime.now().format(TIMESTAMP);
    }

    static String quoted(String text) {
        return QUOTES + "\n" + (text == null ? "" : text.strip()) + "\n" + QUOTES;
    }

    /**
     * Formats one LangChain4j HTTP log message, such as "HTTP request:\n- method: POST\n- url: ...\n- body: {...}",
     * as a timestamped "HTTP REQUEST" line followed by the details in triple quotes, with a JSON body pretty-printed.
     */
    static String formatHttpMessage(String message) {
        String text = message == null ? "" : message.strip();
        int firstLineEnd = text.indexOf('\n');
        String heading = (firstLineEnd < 0 ? text : text.substring(0, firstLineEnd)).replaceAll(":$", "");
        String details = firstLineEnd < 0 ? "" : text.substring(firstLineEnd + 1);

        String bodyMarker = "- body: ";
        int bodyStart = details.indexOf(bodyMarker);
        if (bodyStart >= 0) {
            String body = details.substring(bodyStart + bodyMarker.length()).strip();
            details = details.substring(0, bodyStart) + "- body:\n" + prettyJson(body);
        }
        return now() + "  " + heading.toUpperCase(java.util.Locale.ROOT) + "\n" + quoted(details) + "\n";
    }

    private static String prettyJson(String body) {
        try {
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(JSON.readTree(body));
        } catch (IOException | RuntimeException notJson) {
            return body;
        }
    }

    /** Receives LangChain4j's SLF4J logging and writes info, warn and error messages to the log file. */
    private static final class HttpLogger extends LegacyAbstractLogger {

        private final transient ModelTrafficLog log;

        private HttpLogger(ModelTrafficLog log) {
            this.log = log;
            this.name = "jtroubleshoot.http";
        }

        @Override
        public boolean isTraceEnabled() {
            return false;
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        protected void handleNormalizedLoggingCall(
            org.slf4j.event.Level level,
            Marker marker,
            String messagePattern,
            Object[] arguments,
            Throwable throwable
        ) {
            String message = MessageFormatter.basicArrayFormat(messagePattern, arguments);
            if (throwable != null) {
                message = message + "\n" + throwable;
            }
            log.write(formatHttpMessage(message));
        }
    }

    /** Writes each record's message as is, with no level or source line. */
    private static final class PlainFormatter extends Formatter {
        @Override
        public String format(LogRecord record) {
            return record.getMessage() + System.lineSeparator();
        }
    }
}
