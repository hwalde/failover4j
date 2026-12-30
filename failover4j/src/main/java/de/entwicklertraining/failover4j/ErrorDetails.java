package de.entwicklertraining.failover4j;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Status, text and Retry-After of an exception, read by the names that HTTP clients and SDKs have in common:
 * {@code statusCode()}, {@code getStatusCode()}, {@code headers()}, {@code body()} and so on.
 *
 * @param text all messages and bodies in lower case
 */
record ErrorDetails(Integer status, String text, Duration retryAfter) {

    private static final List<String> STATUS = List.of("statusCode", "getStatusCode", "status", "getStatus", "code",
            "getCode", "httpStatus", "getHttpStatus");
    private static final List<String> BODY = List.of("body", "getResponseBodyAsString", "responseBody",
            "getResponseBody", "getBody");
    private static final List<String> HEADERS = List.of("headers", "getResponseHeaders", "responseHeaders",
            "getHeaders");
    private static final List<String> HEADER_LOOKUP = List.of("firstValue", "getFirst", "values", "header", "get");
    /** Some keep the interesting part one level deeper: api-base, the AWS SDK, Spring's WebClient. */
    private static final List<String> NESTED = List.of("getApiErrorContext", "awsErrorDetails", "sdkHttpResponse",
            "getResponse", "response");

    private static final int MAX_TEXT = 20_000;

    private static final List<Pattern> STATUS_IN_TEXT = List.of(
            Pattern.compile("^\\s*(?:error )?([45]\\d\\d)\\b\\s*(?:[-:{]|$)"),
            Pattern.compile("\\bhttp(?:/[\\d.]+)?(?: status)?(?: code)?[ :=]+([45]\\d\\d)\\b"),
            Pattern.compile("\\bstatus(?: ?code)?[ :=]+([45]\\d\\d)\\b"),
            Pattern.compile("\"(?:code|status)\"\\s*:\\s*\"?([45]\\d\\d)\\b"));

    /** An IllegalStateException("HTTP 503") is a home-made client. "order 17 has status 404" is something else. */
    private static final Pattern STATUS_AT_THE_BEGINNING =
            Pattern.compile("^\\s*(?:http |status |http status )?([45]\\d\\d)\\b");

    private static final Pattern RETRY_IN_TEXT = Pattern.compile(
            "(?:\"?retrydelay\"?\\s*[:=]\\s*\"?|(?:try again|retry) in )((?:[\\d.]+\\s*(?:ms|h|m|s)(?![a-z])){1,4}+)");
    private static final Pattern RETRY_SECONDS_IN_TEXT = Pattern.compile(
            "(?:\"retry_after(?:_seconds)?\"\\s*:\\s*|(?:try again|retry) (?:in|after) )([\\d.]+)(?: ?sec| ?s\\b|\\s*[,}])");
    private static final Pattern DURATION_PART = Pattern.compile("([\\d.]+)\\s*(ms|h|m|s)(?![a-z])");

    static ErrorDetails of(List<Throwable> chain) {
        Integer status = null;
        Duration retryAfter = null;
        StringBuilder text = new StringBuilder();
        for (Throwable error : chain) {
            for (Object source : sources(error)) {
                if (status == null) status = status(source);
                if (retryAfter == null) retryAfter = retryAfterFromHeaders(source);
                append(text, unwrap(read(source, BODY)));
            }
            append(text, error.getMessage());
            for (String name : List.of("type", "errorType", "errorCode", "code")) {
                Object value = unwrap(invoke(error, name));
                if (value != null && !(value instanceof Number)) append(text, value);
            }
        }
        String all = text.toString().toLowerCase(Locale.ROOT);
        if (status == null || status < 400) {
            Integer found = Classifier.isProgrammingError(chain.get(0))
                    ? firstNumber(STATUS_AT_THE_BEGINNING, all) : statusInText(chain, all);
            if (found != null) status = found;
        }
        if (retryAfter == null) retryAfter = retryAfterFromText(all);
        return new ErrorDetails(status, all, retryAfter);
    }

    /** Only what an exception says about itself, not what is written in a message. */
    static Integer statusByMethod(List<Throwable> chain) {
        for (Throwable error : chain) {
            for (Object source : sources(error)) {
                Integer status = status(source);
                if (status != null) return status;
            }
        }
        return null;
    }

    /**
     * api-base has one exception for every 429, and {@code getType()} tells whether it was the rate limit or the quota.
     * Only an enum counts: "quota" in a text can mean both, see Gemini.
     */
    static boolean saysQuota(List<Throwable> chain) {
        return chain.stream().anyMatch(error -> invoke(error, "getType") instanceof Enum<?> type
                && type.name().equalsIgnoreCase("quota"));
    }

    private static List<Object> sources(Throwable error) {
        List<Object> sources = new java.util.ArrayList<>(List.of(error));
        for (int i = 0; i < sources.size() && sources.size() < 5; i++) {
            Object nested = unwrap(read(sources.get(i), NESTED));
            if (nested != null && !sources.contains(nested)) sources.add(nested);
        }
        return sources;
    }

    // ---- status ----

    private static Integer status(Object source) {
        for (String name : STATUS) {
            Object value = unwrap(invoke(source, name));
            if (value != null && !(value instanceof Number)) value = unwrap(invoke(value, "value"));   // HttpStatusCode
            if (value instanceof Integer number && number >= 100 && number < 600) return number;
        }
        return null;
    }

    private static Integer statusInText(List<Throwable> chain, String all) {
        for (Throwable error : chain) {
            if (error.getMessage() == null) continue;
            Integer status = firstNumber(STATUS_IN_TEXT.get(0), error.getMessage().toLowerCase(Locale.ROOT));
            if (status != null) return status;
        }
        for (Pattern pattern : STATUS_IN_TEXT.subList(1, STATUS_IN_TEXT.size())) {
            Integer status = firstNumber(pattern, all);
            if (status != null) return status;
        }
        for (Throwable error : chain) {   // api-base before 2.3: HTTP_429_RateLimitOrQuotaException
            Matcher matcher = Pattern.compile("^HTTP_(\\d{3})_").matcher(error.getClass().getSimpleName());
            if (matcher.find()) return Integer.valueOf(matcher.group(1));
        }
        return null;
    }

    private static Integer firstNumber(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }

    // ---- retry-after ----

    private static Duration retryAfterFromHeaders(Object source) {
        Object headers = unwrap(read(source, HEADERS));
        if (headers == null) return null;
        String millis = header(headers, "retry-after-ms");
        if (millis != null) {
            Duration duration = seconds(millis, 1);
            if (duration != null) return duration;
        }
        String value = header(headers, "retry-after");
        return value == null ? null : parseRetryAfter(value);
    }

    /** Seconds or a date, both are allowed. */
    static Duration parseRetryAfter(String value) {
        Duration duration = seconds(value.strip(), 1000);
        if (duration != null) return duration;
        try {
            Instant date = ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return sensible(Duration.between(Instant.now(), date));
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static Duration retryAfterFromText(String text) {
        Matcher matcher = RETRY_IN_TEXT.matcher(text);
        if (matcher.find()) {
            Duration sum = Duration.ZERO;
            Matcher part = DURATION_PART.matcher(matcher.group(1));
            while (part.find()) {
                double unit = switch (part.group(2)) {
                    case "ms" -> 1;
                    case "s" -> 1_000;
                    case "m" -> 60_000;
                    default -> 3_600_000;
                };
                Duration duration = seconds(part.group(1), unit);
                if (duration != null) sum = sum.plus(duration);
            }
            return sensible(sum);
        }
        matcher = RETRY_SECONDS_IN_TEXT.matcher(text);
        return matcher.find() ? seconds(matcher.group(1), 1000) : null;
    }

    private static Duration seconds(String number, double millisPerUnit) {
        try {
            return sensible(Duration.ofMillis((long) Math.ceil(Double.parseDouble(number) * millisPerUnit)));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Duration sensible(Duration duration) {
        return duration.isPositive() && duration.compareTo(Duration.ofDays(31)) <= 0 ? duration : null;
    }

    private static String header(Object headers, String name) {
        if (headers instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (name.equalsIgnoreCase(String.valueOf(entry.getKey()))) return text(unwrap(entry.getValue()));
            }
            return null;
        }
        for (String lookup : HEADER_LOOKUP) {
            Object value = unwrap(invoke(headers, lookup, name));
            if (value != null) return text(value);
        }
        return null;
    }

    // ---- reflection ----

    private static Object read(Object source, List<String> names) {
        for (String name : names) {
            Object value = invoke(source, name);
            if (value != null) return value;
        }
        return null;
    }

    /** Null if there is no such method, or if it does not want to be called. */
    private static Object invoke(Object target, String name, String... arguments) {
        if (target instanceof String || target instanceof Number) return null;
        Class<?>[] types = new Class<?>[arguments.length];
        java.util.Arrays.fill(types, String.class);
        Method method = find(target.getClass(), name, types);
        if (method == null) return null;
        try {
            return method.invoke(target, (Object[]) arguments);
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            return null;
        }
    }

    /** A public method of a public type. SDKs like to return internal classes behind public interfaces. */
    private static Method find(Class<?> type, String name, Class<?>[] parameters) {
        if (type == null) return null;
        if (Modifier.isPublic(type.getModifiers())) {
            try {
                Method method = type.getMethod(name, parameters);
                if (Modifier.isPublic(method.getDeclaringClass().getModifiers())
                        && method.getReturnType() != void.class) return method;
            } catch (NoSuchMethodException | LinkageError e) {
                // perhaps a supertype has it
            }
        }
        for (Class<?> parent : type.getInterfaces()) {
            Method method = find(parent, name, parameters);
            if (method != null) return method;
        }
        return find(type.getSuperclass(), name, parameters);
    }

    private static Object unwrap(Object value) {
        if (value instanceof Optional<?> optional) return unwrap(optional.orElse(null));
        if (value instanceof Collection<?> collection) return collection.isEmpty() ? null : unwrap(collection.iterator().next());
        return value;
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static void append(StringBuilder text, Object value) {
        if (value == null || text.length() > MAX_TEXT) return;
        if (value instanceof byte[] bytes) value = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        String string = value.toString();
        text.append(string, 0, Math.min(string.length(), MAX_TEXT)).append('\n');
    }
}
