package dae.pc.simulator.config;

import org.slf4j.MDC;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The request and correlation ids, see RequestIdFilter:
 * <ul>
 *   <li>a request id, X-Request-ID, names one HTTP request. The app takes the caller's, if it is valid, or makes one,
 *   returns it in the response's header and its problem details' requestId, and logs it, so a user can quote it and
 *   the request's log lines and trace can be found with it</li>
 *   <li>a correlation id, X-Correlation-ID, names a unit of work, e.g. a sim-api request or a sim-worker's daily task,
 *   and goes with every call made for it, so the logs of all the services it reaches can be found with one id, even
 *   when the work is many traces</li>
 * </ul>
 * Both are in the logs, the MDC's requestId and correlationId, next to the trace and span ids, and are attributes of
 * the request's span, never a span's name or a metric's tag.
 */
public final class RequestIds {

    public static final String REQUEST_HEADER = "X-Request-ID";
    public static final String CORRELATION_HEADER = "X-Correlation-ID";
    /** The MDC keys, and the request attributes' names. */
    public static final String REQUEST_ID = "requestId";
    public static final String CORRELATION_ID = "correlationId";

    /** 1 to 128 letters, digits, '.', '_', ':' or '-', so an id from a caller can't break a log line or a header. */
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private RequestIds() {
    }

    /** A new id, a random UUID. */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    /** Whether an id from a caller can be used. */
    public static boolean valid(String id) {
        return id != null && VALID.matcher(id).matches();
    }

    /** The current request's or task's correlation id, null if none. */
    public static String correlationId() {
        return MDC.get(CORRELATION_ID);
    }
}
