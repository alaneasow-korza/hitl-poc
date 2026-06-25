package ai.korza.poc.authchannel.notification;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Pre-filter that wraps {@code POST /authentication-channel/slack/*}
 * requests with a {@link CachedBodyHttpServletRequest} so downstream code
 * (controller, message converters) sees the exact bytes the client sent.
 *
 * <p>The filter runs at {@link Ordered#HIGHEST_PRECEDENCE} so it gets the
 * body before any other Spring or Tomcat machinery has a chance to decode
 * and re-encode form-urlencoded content. Without this, Slack signature
 * verification fails because the bytes our app hashes differ from what Slack
 * signed (verified against ngrok's request inspector — Slack sent 3167
 * bytes, our app was receiving 3159 due to form-parser re-serialisation).
 *
 * <p>Active only when {@code rsa.hitl.authchannel.slack.enabled=true}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "rsa.hitl.authchannel.slack", name = "enabled", havingValue = "true")
public class SlackRawBodyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SlackRawBodyFilter.class);
    private static final String SLACK_PATH_PREFIX = "/authentication-channel/slack/";

    @Override
    protected void doFilterInternal(final HttpServletRequest request,
                                    final HttpServletResponse response,
                                    final FilterChain filterChain) throws ServletException, IOException {
        if (!request.getRequestURI().startsWith(SLACK_PATH_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }
        final CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(request);
        log.info("SlackRawBodyFilter captured {} body bytes for {} {}",
                wrapped.getCachedBody().length, request.getMethod(), request.getRequestURI());
        filterChain.doFilter(wrapped, response);
    }
}
