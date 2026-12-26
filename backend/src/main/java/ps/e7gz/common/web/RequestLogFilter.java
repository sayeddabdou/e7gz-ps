package ps.e7gz.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import ps.e7gz.common.error.ApiErrorCode;
import ps.e7gz.common.observability.OperationalMeters;

/**
 * One log line per request (arch 11 section 5.1; E7-100): method, endpoint, status, outcome code, duration and who
 * called, under the request's correlation ID; and the count of API errors by code (section 5.3).
 *
 * <p>The endpoint is the route pattern ({@code /api/v1/customer/venues/{venueId}}), never the path or the query string:
 * a path no route matched is {@code unmatched}, because it is whatever a stranger typed. The caller is only its type:
 * no account ID, name or phone (NFR-21). An asynchronous request (the venue live stream) is one line, when it ends.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);

    private static final String STARTED = RequestLogFilter.class.getName() + ".STARTED";
    private static final String ERROR_CODE = RequestLogFilter.class.getName() + ".ERROR_CODE";
    static final String PRINCIPAL_TYPE = RequestLogFilter.class.getName() + ".PRINCIPAL_TYPE";

    /** Notes the code this request is answered with; called where the failure body is built. */
    static void answeredWith(ApiErrorCode code) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(ERROR_CODE, code, RequestAttributes.SCOPE_REQUEST);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = request.getAttribute(STARTED) instanceof Long first ? first : System.nanoTime();
        request.setAttribute(STARTED, started);
        boolean failed = true;
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            if (!request.isAsyncStarted()) {
                write(request, failed ? HttpStatus.INTERNAL_SERVER_ERROR.value() : response.getStatus(), started);
            }
        }
    }

    private static void write(HttpServletRequest request, int status, long started) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String endpoint = pattern == null ? "unmatched" : pattern.toString();
        String outcome = request.getAttribute(ERROR_CODE) instanceof ApiErrorCode code ? code.name()
                : status >= 400 ? "UNEXPECTED" : "OK";
        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        if (status >= 400) {
            OperationalMeters.apiError(outcome);
        }
        log.atInfo().addKeyValue("method", request.getMethod()).addKeyValue("endpoint", endpoint)
                .addKeyValue("status", status).addKeyValue("outcome", outcome).addKeyValue("durationMs", millis)
                .addKeyValue("principalType", request.getAttribute(PRINCIPAL_TYPE))
                .log("{} {} {} {} in {} ms", request.getMethod(), endpoint, status, outcome, millis);
    }

    /** The async dispatch ends the request: its line is written then. */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }
}
