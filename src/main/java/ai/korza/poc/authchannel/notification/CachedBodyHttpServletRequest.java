package ai.korza.poc.authchannel.notification;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.util.StreamUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Servlet-request wrapper that reads the request body into memory once and
 * serves replayable copies of it on every subsequent {@link #getInputStream}
 * / {@link #getReader} call.
 *
 * <p>Why this exists: when {@code Content-Type} is
 * {@code application/x-www-form-urlencoded}, Spring (via
 * {@code FormHttpMessageConverter} and Tomcat's eager form-parameter
 * parsing) reads, decodes, and re-serialises the body before the controller
 * sees it. The re-serialised bytes are <em>not byte-identical</em> to what
 * the client sent (we observed an 8-byte drop in a real Slack payload). For
 * Slack interactivity, the body bytes must be passed to HMAC verification
 * unchanged — any re-encoding breaks the signature.
 *
 * <p>Captured at filter-time, before any framework code touches the stream.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] cachedBody;

    public CachedBodyHttpServletRequest(final HttpServletRequest request) throws IOException {
        super(request);
        this.cachedBody = StreamUtils.copyToByteArray(request.getInputStream());
    }

    public byte[] getCachedBody() {
        return cachedBody;
    }

    @Override
    public ServletInputStream getInputStream() {
        return new CachedServletInputStream(cachedBody);
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }

    private static final class CachedServletInputStream extends ServletInputStream {
        private final ByteArrayInputStream delegate;

        private CachedServletInputStream(final byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public boolean isFinished() {
            return delegate.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(final ReadListener listener) {
            // Synchronous read — no async listener support needed for this POC.
        }

        @Override
        public int read() {
            return delegate.read();
        }
    }
}
