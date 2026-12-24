package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.HttpFailureException;
import org.json.JSONException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** With a real parser, that is why it is not in the core, which knows none. */
class UnreadableAnswerTest {

    @Test
    void aParserThatFailsBecauseOfTheConnectionOrAnErrorPageIsNotTheModelsFault() {
        var parser = new JSONException("A JSONObject text must begin with '{' at 1");
        assertThat(Failure.of(new HttpFailureException(503, "<html>", null).initCause(parser)).kind()).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(Failure.of(new HttpFailureException(401, "<html>", null).initCause(parser)).kind()).isEqualTo(FailureKind.ACCOUNT);
        assertThat(Failure.of(new HttpFailureException(429, "<html>", null).initCause(parser)).kind()).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(Failure.of(new JSONException("cannot read", new java.net.SocketException("Connection reset"))).kind())
                .isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(Failure.of(new JSONException("cut off", new java.io.EOFException())).kind()).isEqualTo(FailureKind.UNUSABLE);
        assertThat(Failure.of(new JSONException("Expected a ',' after HTTP 503 at 12")).kind()).isEqualTo(FailureKind.UNUSABLE);
    }
}
