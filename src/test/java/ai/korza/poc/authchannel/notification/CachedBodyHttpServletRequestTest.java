package ai.korza.poc.authchannel.notification;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link CachedBodyHttpServletRequest}. The interesting
 * behaviour is that the body is captured once and re-served on every
 * subsequent {@code getInputStream} / {@code getReader} call — the wrapped
 * request's stream can be consumed by the framework without losing the
 * bytes our HMAC verifier needs.
 */
class CachedBodyHttpServletRequestTest {

    @Test
    void capturesBody_bytesExactlyAsSent() throws Exception {
        final byte[] payload = "payload=%7B%22type%22%3A%22block_actions%22%7D".getBytes(StandardCharsets.UTF_8);
        final MockHttpServletRequest underlying = new MockHttpServletRequest("POST", "/slack");
        underlying.setContentType("application/x-www-form-urlencoded");
        underlying.setContent(payload);

        final CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(underlying);

        assertThat(wrapped.getCachedBody()).isEqualTo(payload);
    }

    @Test
    void getInputStream_replays_acrossMultipleReads() throws Exception {
        final byte[] payload = "abc=def".getBytes(StandardCharsets.UTF_8);
        final MockHttpServletRequest underlying = new MockHttpServletRequest("POST", "/x");
        underlying.setContent(payload);

        final CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(underlying);

        // First read consumes the wrapper stream — but the cached bytes survive,
        // so a second read returns the same content.
        final byte[] first = wrapped.getInputStream().readAllBytes();
        final byte[] second = wrapped.getInputStream().readAllBytes();
        assertThat(first).isEqualTo(payload);
        assertThat(second).isEqualTo(payload);
    }

    @Test
    void getReader_returnsCachedBody() throws Exception {
        final byte[] payload = "hello world".getBytes(StandardCharsets.UTF_8);
        final MockHttpServletRequest underlying = new MockHttpServletRequest("POST", "/x");
        underlying.setContent(payload);

        final CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(underlying);

        try (BufferedReader reader = wrapped.getReader()) {
            assertThat(reader.readLine()).isEqualTo("hello world");
        }
    }

    @Test
    void preservesUrlEncodedBody_including_plus_signs() throws Exception {
        // The bug we're guarding against: Spring's FormHttpMessageConverter
        // would re-serialise this and drop "payload=" (8 bytes), making the
        // HMAC verification fail. The wrapper must return the exact bytes.
        final String raw = "payload=text%22%3A%22Approval+required%22";
        final byte[] payload = raw.getBytes(StandardCharsets.UTF_8);
        final MockHttpServletRequest underlying = new MockHttpServletRequest("POST", "/slack/interact");
        underlying.setContentType("application/x-www-form-urlencoded");
        underlying.setContent(payload);

        final CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(underlying);

        assertThat(new String(wrapped.getCachedBody(), StandardCharsets.UTF_8)).isEqualTo(raw);
        assertThat(wrapped.getCachedBody().length).isEqualTo(raw.length());
    }
}
