package de.entwicklertraining.failover4j;

import java.io.EOFException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.FileSystemException;
import java.time.DateTimeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Finds out what an exception means, whichever SDK it comes from. No SDK is a dependency: {@link ErrorDetails} reads
 * what they all have in common, and the wording of the providers does the rest.
 *
 * <p>The order matters. The text is more precise than the status: a 429 can mean "wait a second" or "your money is
 * gone", and a 400 "invalid API key" or "conversation too long".
 */
final class Classifier {

    private static final Pattern CONTEXT = any(
            "context_length_exceeded", "context length", "context window", "maximum context", "context_window",
            "prompt is too long", "prompt_too_long", "input is too long", "input length and", "exceeds the maximum number of tokens",
            "input token count", "request_too_large", "reduce the length of the messages");

    private static final Pattern NOT_SUPPORTED = any(
            "no endpoints found that support", "no endpoints found that can handle", "does not support tool",
            "does not support image", "does not support audio", "does not support video", "does not support file",
            "image input is not supported", "tool use is not supported");

    private static final Pattern REFUSED = any(
            "content_filter", "content_policy", "misalignment_policy_violation",
            "\"refusal\"", "content management policy", "content policy", "prohibited_content",
            "responsibleaipolicyviolation", "requires moderation", "input was flagged", "guardrail_intervened",
            "output blocked by content filtering", "usage policy", "usage policies", "acceptable use", "safety system",
            "violates our", "violation of our", "model refused to comply");

    /** Not the question is unwelcome but you are. */
    private static final Pattern LOCKED_OUT = Pattern.compile(
            "\\b(?:account|organi[sz]ation|project|api key|access)\\b[^.\\n]{0,60}\\b(?:disabled|suspended|deactivated|terminated|banned|revoked)\\b");

    private static final Pattern THREAT = Pattern.compile("\\b(?:may|might|could|would|if|(?:can|will) (?:be|get|lead|result))\\b");

    private static final Pattern ACCOUNT = any(
            "insufficient_quota", "insufficient balance", "insufficient credits", "insufficient_balance",
            "credit balance is too low", "requires more credits", "billing_hard_limit", "billing_error",
            "billing hard limit", "\"billing_", "payment_required", "credit_balance_exhausted", "no credits remaining",
            "out of credits", "key limit exceeded", "monthly limit", "spending limit", "budget limit exceeded", "spend limit", "spend_limit",
            "usage_limit_exceeded", "usage limits", "invalid api key", "invalid_api_key", "incorrect api key", "api key not valid", "valid api key",
            "api_key_invalid", "invalid x-api-key", "authentication_error", "no auth credentials",
            "user not found", "unsupported_country_region_territory", "user location is not supported",
            "account is not active", "account_deactivated", "prepayment credits are depleted");

    private static final Pattern MODEL = any(
            "model_not_found", "not a valid model id", "no endpoints found", "no allowed providers",
            "model_decommissioned", "deploymentnotfound", "model does not exist",
            "invalid_model", "unknown model", "blocked by guardrail", "has been retired", "no longer available", "invalid model id",
            "model identifier is invalid", "access to the model", "access to model", "on-demand throughput isn");

    private static final Pattern RATE = any(
            "rate limit", "rate_limit", "ratelimit", "too many requests", "too many tokens", "throttlingexception",
            "resource_exhausted");

    private static final Pattern OVERLOADED = any(
            "overloaded", "service unavailable", "server_error", "api_error", "internal server error", "bad gateway",
            "temporarily unavailable", "engine is currently", "upstream error", "provider returned error",
            "connection reset", "connection refused", "connection closed", "stream ended without");

    /**
     * OpenRouter's words for "the provider behind the model did not take it". With status 400 the request reached a
     * provider and was rejected there. Another model often accepts the very same request.
     */
    private static final String REJECTED_BEHIND_THE_GATEWAY = "provider returned error";

    /**
     * OpenRouter's 402 for "too much of your credit is tied up in running requests". The credit is not gone, the
     * answer says how long to wait. Its other 402s mean that you have to pay.
     */
    private static final String BUDGET_IN_FLIGHT = "in_flight_budget";

    private static final Pattern MADE_UP = Pattern.compile("^(?:Unknown (?:or missing )?tool|Failed to parse)");

    private static final Pattern NOT_CONNECTED = any("connect timed out", "connection timed out", "connect timeout");

    private static final Pattern TIMED_OUT = any("timed out", "timeout");

    private Classifier() {
    }

    static Failure classify(Throwable error) {
        List<Throwable> chain = chain(error);
        FailureKind own = ourOwn(chain);
        if (own != null) return new Failure(own, null, message(error, chain), null, error);

        int parser = 0;
        while (parser < chain.size() && !isUnreadableAnswer(chain.get(parser))) parser++;
        if (parser < chain.size()) return unreadable(error, chain, chain.subList(parser + 1, chain.size()));

        ErrorDetails details = ErrorDetails.of(chain);
        FailureKind kind = details.status() != null && details.status() >= 400
                ? byStatus(details.status(), details.text())
                : withoutStatus(chain, details.text());
        if (kind == FailureKind.RATE_LIMITED && ErrorDetails.saysQuota(chain)) kind = FailureKind.ACCOUNT;
        return new Failure(kind, details.status(), message(error, chain), details.retryAfter(), error);
    }

    /**
     * A parser gave up. Usually the model wrote nonsense, but it may have been an error page or a lost connection. The
     * messages do not count here, because parsers like to quote what they have read, and wrappers quote the parser.
     */
    private static Failure unreadable(Throwable error, List<Throwable> chain, List<Throwable> causes) {
        Integer status = ErrorDetails.statusByMethod(chain);
        if (status != null && status >= 400) {
            ErrorDetails details = ErrorDetails.of(chain.stream().filter(e -> !isUnreadableAnswer(e)).toList());
            return new Failure(byStatus(status, details.text()), status, message(error, chain), details.retryAfter(), error);
        }
        List<Throwable> connection = causes.stream().filter(Classifier::isBrokenConnection).toList();
        FailureKind kind = connection.isEmpty() ? FailureKind.UNUSABLE
                : withoutStatus(connection, ErrorDetails.of(connection).text());
        return new Failure(kind, null, message(error, chain), null, error);
    }

    /** "Your account has been suspended", but not "repeated violations may result in your account being suspended". */
    private static boolean isLockedOut(String text) {
        for (String sentence : text.split("[.!\\n]")) {
            if (LOCKED_OUT.matcher(sentence).find() && !THREAT.matcher(sentence).find()) return true;
        }
        return false;
    }

    static Duration ownLimit(Throwable error) {
        for (Throwable e : chain(error)) {
            if (e instanceof OwnLimitException limit) return limit.free();
        }
        return null;
    }

    private static FailureKind ourOwn(List<Throwable> chain) {
        for (Throwable error : chain) {
            if (error instanceof UnusableAnswerException unusable) {
                return unusable.isRefusal() ? FailureKind.REFUSED : FailureKind.UNUSABLE;
            }
            if (error instanceof OwnLimitException) return FailureKind.OWN_LIMIT;
            if (error instanceof AttemptTimeoutException) return FailureKind.TIMEOUT;
            if (error instanceof AllRoutesFailedException) return FailureKind.UNAVAILABLE;   // a failover in a failover
            if (error instanceof InterruptedException || isCancellation(error)) return FailureKind.CANCELLED;
        }
        return null;
    }

    /** Not everybody uses the one of the JDK. CancellationToken4J has its own, with the same name. */
    private static boolean isCancellation(Throwable error) {
        return error instanceof CancellationException || error.getClass().getSimpleName().equals("CancellationException");
    }

    private static FailureKind byStatus(int status, String text) {
        if (status < 500) {
            if (status == 402 && text.contains(BUDGET_IN_FLIGHT)) return FailureKind.RATE_LIMITED;
            if (isLockedOut(text)) return FailureKind.ACCOUNT;
            if (status != 429 && CONTEXT.matcher(text).find()) return FailureKind.CONTEXT_TOO_LONG;
            if (status != 429 && NOT_SUPPORTED.matcher(text).find()) return FailureKind.NOT_SUPPORTED;
            if (status != 429 && REFUSED.matcher(text).find()) return FailureKind.REFUSED;
            if (ACCOUNT.matcher(text).find()) return FailureKind.ACCOUNT;
            if (status != 429 && MODEL.matcher(text).find()) return FailureKind.MODEL_NOT_FOUND;
        }
        return switch (status) {
            case 401, 402, 403 -> FailureKind.ACCOUNT;
            case 404, 410 -> FailureKind.MODEL_NOT_FOUND;
            case 408, 504, 524 -> FailureKind.TIMEOUT;
            case 409, 424, 425 -> FailureKind.UNAVAILABLE;
            case 413 -> FailureKind.CONTEXT_TOO_LONG;
            case 400, 422 -> text.contains(REJECTED_BEHIND_THE_GATEWAY)
                    ? FailureKind.NOT_SUPPORTED : FailureKind.BAD_REQUEST;
            case 429 -> FailureKind.RATE_LIMITED;
            default -> status >= 500 ? FailureKind.UNAVAILABLE : FailureKind.BAD_REQUEST;
        };
    }

    /**
     * A 403 that says nothing about keys or credit may concern a single model. Blocking the whole account for it would
     * take the other models away as well.
     */
    static boolean concernsTheWholeAccount(Failure failure) {
        return failure.status() == null || failure.status() != 403
                || ACCOUNT.matcher(failure.message().toLowerCase(java.util.Locale.ROOT)).find();
    }

    private static FailureKind withoutStatus(List<Throwable> chain, String text) {
        FailureKind byType = byType(chain);
        if (byType == FailureKind.BAD_REQUEST) return byType;
        if (NOT_SUPPORTED.matcher(text).find()) return FailureKind.NOT_SUPPORTED;
        if (CONTEXT.matcher(text).find()) return FailureKind.CONTEXT_TOO_LONG;
        if (REFUSED.matcher(text).find()) return FailureKind.REFUSED;
        if (ACCOUNT.matcher(text).find()) return FailureKind.ACCOUNT;
        if (MODEL.matcher(text).find()) return FailureKind.MODEL_NOT_FOUND;
        if (RATE.matcher(text).find()) return FailureKind.RATE_LIMITED;
        if (NOT_CONNECTED.matcher(text).find()) return FailureKind.UNAVAILABLE;
        // Some SDKs stop a slow request by closing the socket: "Request timed out after 60s", caused by "Socket closed".
        if (byType == FailureKind.UNAVAILABLE && TIMED_OUT.matcher(text).find()) return FailureKind.TIMEOUT;
        if (byType != null) return byType;
        if (OVERLOADED.matcher(text).find()) return FailureKind.UNAVAILABLE;
        if (TIMED_OUT.matcher(text).find()) return FailureKind.TIMEOUT;
        // Comes last, because OpenRouter4J also reports errors of the provider that way if they arrive with status 200.
        if (chain.stream().anyMatch(Classifier::isUnusableResponse)) return FailureKind.UNUSABLE;
        return FailureKind.UNKNOWN;
    }

    /** From the inside out: the innermost exception is the cause, the outer ones often only say "Request failed". */
    private static FailureKind byType(List<Throwable> chain) {
        for (int i = chain.size() - 1; i >= 0; i--) {
            FailureKind kind = byType(chain.get(i));
            if (kind != null) return kind;
        }
        return null;
    }

    private static FailureKind byType(Throwable error) {
        String name = error.getClass().getName();
        String simple = error.getClass().getSimpleName();
        if (simple.startsWith("RateLimit") || simple.startsWith("Throttling")) return FailureKind.RATE_LIMITED;
        if (simple.startsWith("Authentication") || simple.startsWith("AccessDenied")) return FailureKind.ACCOUNT;
        if (simple.equals("ModelNotFoundException")) return FailureKind.MODEL_NOT_FOUND;
        if (simple.equals("ContentFilteredException")) return FailureKind.REFUSED;
        if (simple.equals("TransientAiException") || simple.equals("InternalServerException")) {
            return FailureKind.UNAVAILABLE;
        }
        if (error instanceof TimeoutException || error instanceof InterruptedIOException || simple.contains("Timeout")) {
            // api-base wraps the real error in a "Maximum retries exhausted" timeout. That one has a cause and was
            // looked at first.
            return FailureKind.TIMEOUT;
        }
        if (error instanceof FileNotFoundException || error instanceof FileSystemException) return FailureKind.BAD_REQUEST;
        if (error instanceof IOException || simple.endsWith("IoException")) return FailureKind.UNAVAILABLE;
        if (name.startsWith("java.nio.channels.")) return FailureKind.UNAVAILABLE;   // unknown host, closed channel
        if (isProgrammingError(error)) return FailureKind.BAD_REQUEST;
        return null;
    }

    /** The answer was supposed to be JSON, a number, a date or an enum, and is not. */
    private static boolean isUnreadableAnswer(Throwable error) {
        String name = error.getClass().getName();
        return name.startsWith("com.fasterxml.jackson.") || name.startsWith("tools.jackson.")
                || name.startsWith("com.google.gson.") || name.startsWith("jakarta.json.")
                || name.equals("org.json.JSONException") || quotesTheModel(error)
                || error instanceof NumberFormatException || error instanceof DateTimeException
                || error instanceof IllegalArgumentException && String.valueOf(error.getMessage()).startsWith("No enum constant");
    }

    /** The client says so itself, like api-base with its ApiResponseUnusableException. */
    private static boolean isUnusableResponse(Throwable error) {
        return error.getClass().getSimpleName().endsWith("ResponseUnusableException");
    }

    /** These quote what the model made up, and a tool named "get_rate_limit" is not a rate limit. */
    private static boolean quotesTheModel(Throwable error) {
        return isUnusableResponse(error) && MADE_UP.matcher(String.valueOf(error.getMessage())).find();
    }

    /** The parser failed because the connection did. An EOF only means that the JSON was cut off. */
    private static boolean isBrokenConnection(Throwable error) {
        return !isUnreadableAnswer(error)
                && (error instanceof IOException && !(error instanceof EOFException) || error instanceof TimeoutException);
    }

    /** Asking another provider does not repair a NullPointerException. */
    static boolean isProgrammingError(Throwable error) {
        return error instanceof NullPointerException || error instanceof ClassCastException
                || error instanceof IllegalArgumentException || error instanceof IllegalStateException
                || error instanceof IndexOutOfBoundsException || error instanceof UnsupportedOperationException
                || error instanceof ArithmeticException || error instanceof ReflectiveOperationException;
    }

    /** The outermost message, plus the innermost one if it says more: "Request failed: Read timed out". */
    private static String message(Throwable error, List<Throwable> chain) {
        String outer = describe(error);
        String inner = describe(chain.get(chain.size() - 1));
        return outer.contains(inner) || inner.contains(outer) && outer.length() > 0
                ? (outer.length() >= inner.length() ? outer : inner)
                : outer + ": " + inner;
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    static List<Throwable> chain(Throwable error) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable e = error; e != null && !chain.contains(e) && chain.size() < 20; e = e.getCause()) chain.add(e);
        return chain;
    }

    private static Pattern any(String... phrases) {
        StringBuilder regex = new StringBuilder();
        for (String phrase : phrases) regex.append(regex.isEmpty() ? "" : "|").append(Pattern.quote(phrase));
        return Pattern.compile(regex.toString());
    }
}
