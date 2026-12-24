package com.abhis.retail.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Turns failures into safe RFC 9457 problem responses. Never leaks SQL or stack traces. */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setTitle(title);
        return p;
    }

    @ExceptionHandler(Errors.NotFound.class) ProblemDetail notFound(Errors.NotFound e) { return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage()); }
    @ExceptionHandler(Errors.Unauthorized.class) ProblemDetail unauthorizedCall(Errors.Unauthorized e) { return problem(HttpStatus.UNAUTHORIZED, "Unauthorized", "The request could not be authenticated."); }
    @ExceptionHandler(Errors.Mfa.class) ProblemDetail mfa(Errors.Mfa e) { ProblemDetail p = problem(HttpStatus.UNAUTHORIZED, "Second step needed", e.getMessage()); p.setProperty("code", e.code); return p; }
    @ExceptionHandler(Errors.Conflict.class) ProblemDetail conflict(Errors.Conflict e) { return problem(HttpStatus.CONFLICT, "Conflict", e.getMessage()); }
    @ExceptionHandler({Errors.Invalid.class, IllegalArgumentException.class})
    ProblemDetail invalid(RuntimeException e) { return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Please check the details", e.getMessage()); }
    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail denied(AccessDeniedException e) { return problem(HttpStatus.FORBIDDEN, "Not allowed", "You do not have permission to do this."); }
    @ExceptionHandler(AuthenticationException.class)
    ProblemDetail unauthenticated(AuthenticationException e) { return problem(HttpStatus.UNAUTHORIZED, "Sign-in needed", "Username or password was not accepted."); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException e) {
        ProblemDetail p = problem(HttpStatus.UNPROCESSABLE_ENTITY, "Please check the details", "Some fields need attention.");
        Map<String, String> fields = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
        p.setProperty("fields", fields);
        return p;
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrity(DataIntegrityViolationException e) {
        String state = null;
        if (e.getMostSpecificCause() instanceof SQLException s) state = s.getSQLState();
        log.warn("Data integrity violation sqlstate={}", state);
        if ("23505".equals(state)) return problem(HttpStatus.CONFLICT, "Already exists", "That value is already in use.");
        if ("23503".equals(state)) return problem(HttpStatus.CONFLICT, "Related record problem", "A related record is missing or still in use.");
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Rule violated", "That change breaks a data rule and was not saved.");
    }

    /** Client mistakes in the HTTP request itself are the client's, not a server fault: never report them as 500. */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    ProblemDetail noRoute(org.springframework.web.servlet.resource.NoResourceFoundException e) { return problem(HttpStatus.NOT_FOUND, "Not found", "There is nothing at that address."); }
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    ProblemDetail wrongMethod(org.springframework.web.HttpRequestMethodNotSupportedException e) { return problem(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed", "That address does not accept this kind of request."); }
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    ProblemDetail wrongMedia(org.springframework.web.HttpMediaTypeNotSupportedException e) { return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported content type", "Send the request as JSON."); }
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class, org.springframework.web.bind.MissingServletRequestParameterException.class,
                       org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class, org.springframework.web.bind.MissingRequestHeaderException.class})
    ProblemDetail malformed(Exception e) { return problem(HttpStatus.BAD_REQUEST, "Request could not be read", "The request is missing something or is not in the expected format."); }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Unhandled error", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong", "The problem has been logged. Please try again.");
    }
}
