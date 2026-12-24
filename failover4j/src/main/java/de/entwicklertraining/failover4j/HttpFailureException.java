package de.entwicklertraining.failover4j;

import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.regex.Pattern;

/**
 * For everyone who talks to a provider with {@link java.net.http.HttpClient}, which does not throw on a 429 or 500.
 *
 * <pre>{@code
 * String body = HttpFailureException.check(http.send(request, BodyHandlers.ofString())).body();
 * }</pre>
 */
public class HttpFailureException extends RuntimeException {

    /** OpenRouter reports some errors with status 200, either on top or in the choice that went wrong. */
    private static final Pattern ERROR_WITH_STATUS_200 = Pattern.compile(
            "^\\s*\\{(?:\\s*\"(?:id|user_id)\"\\s*:\\s*(?:\"[^\"]*\"|null)\\s*,)?\\s*\"error\"\\s*:\\s*\\{"
                    + "|\"finish_reason\"\\s*:\\s*\"error\"");

    private final int statusCode;
    private final String body;
    private final transient HttpHeaders headers;

    public HttpFailureException(int statusCode, String body, HttpHeaders headers) {
        super(Text.shorten("HTTP " + statusCode + " " + body));
        this.statusCode = statusCode;
        this.body = body == null ? "" : body;
        this.headers = headers;
    }

    /** Returns the response if it is good, throws if it reports an error. */
    public static HttpResponse<String> check(HttpResponse<String> response) {
        boolean ok = response.statusCode() >= 200 && response.statusCode() < 300
                && !ERROR_WITH_STATUS_200.matcher(response.body()).find();
        if (ok) return response;
        throw new HttpFailureException(response.statusCode(), response.body(), response.headers());
    }

    public int statusCode() {
        return statusCode;
    }

    public String body() {
        return body;
    }

    /** May be null. */
    public HttpHeaders headers() {
        return headers;
    }
}
