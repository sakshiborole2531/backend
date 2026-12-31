package com.gxp.appstudio.web;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.service.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** One error format for the whole API. Internal details go to the log, never to the browser. */
@RestControllerAdvice
public class ApiExceptionHandler {

    /** @param traceId finds the entry in the server log; empty for expected problems */
    public record Problem(int status, String code, String message, Map<String, String> fields, String traceId) {
    }

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final AuditService audit;

    public ApiExceptionHandler(AuditService audit) {
        this.audit = audit;
    }

    private static ResponseEntity<Problem> answer(int status, String code, String message, Map<String, String> fields) {
        return ResponseEntity.status(status).body(new Problem(status, code, message, fields, ""));
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Problem> expected(ApiException e, HttpServletRequest request) {
        if (e.status() == 403 && request.getUserPrincipal() != null) {
            audit.logDenied(request.getUserPrincipal().getName(), request.getMethod() + " " + request.getRequestURI(), e.getMessage());
        }
        return answer(e.status(), e.code(), e.getMessage(), e.fields());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Problem> invalid(MethodArgumentNotValidException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(error -> fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return answer(422, "INVALID", "Check the marked fields.", fields);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<Problem> unreadable(Exception e) {
        LOG.debug("Unreadable request", e);
        return answer(400, "BAD_REQUEST", "The request could not be read.", Map.of());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Problem> tooLarge(MaxUploadSizeExceededException e) {
        return answer(413, "TOO_LARGE", "The file is too large.", Map.of());
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, DataIntegrityViolationException.class})
    public ResponseEntity<Problem> collision(Exception e) {
        LOG.info("A change collided with another one: {}", e.getMessage());
        return answer(409, "CONFLICT", "Someone else changed this at the same moment, or the entry exists. Load it again and repeat your change.", Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Problem> unexpected(Exception e) throws Exception {
        if (e instanceof org.springframework.web.ErrorResponse || e instanceof org.springframework.security.core.AuthenticationException || e instanceof org.springframework.security.access.AccessDeniedException) {
            throw e;
        }
        String trace = UUID.randomUUID().toString();
        LOG.error("Request failed, trace {}", trace, e);
        return ResponseEntity.status(500).body(new Problem(500, "ERROR", "Something went wrong on the server. Give this number to your administrator: " + trace, Map.of(), trace));
    }
}
