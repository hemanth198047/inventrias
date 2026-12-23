package com.abhis.retail.common;

/** Business-level exceptions mapped to HTTP problems by {@link GlobalExceptionHandler}. */
public final class Errors {
    private Errors() {}
    public static class NotFound extends RuntimeException { public NotFound(String m) { super(m); } }
    public static class Conflict extends RuntimeException { public Conflict(String m) { super(m); } }
    public static class Invalid extends RuntimeException { public Invalid(String m) { super(m); } }
    /** Signature or credential failure on a machine-to-machine endpoint. The message is deliberately uninformative. */
    public static class Unauthorized extends RuntimeException { public Unauthorized() { super("unauthorized"); } }
}
