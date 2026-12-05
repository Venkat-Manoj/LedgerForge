package dev.venkat.ledgerforge.api;

import dev.venkat.ledgerforge.service.LedgerException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(LedgerException.class)
    ProblemDetail ledger(LedgerException ex) {
        var result = ProblemDetail.forStatusAndDetail(ex.status(), ex.getMessage());
        result.setTitle(ex.status().getReasonPhrase());
        return result;
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException ex) {
        var result = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed.");
        result.setTitle("Invalid request");
        return result;
    }
}
