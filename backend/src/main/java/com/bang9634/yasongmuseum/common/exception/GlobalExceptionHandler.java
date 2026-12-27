package com.bang9634.yasongmuseum.common.exception;

import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.bang9634.yasongmuseum.auth.exception.TooManyLoginAttemptsException;
import com.bang9634.yasongmuseum.common.dto.ErrorResponse;

import lombok.extern.slf4j.Slf4j;

/**
 * Global exception handler to manage business exceptions across the application.
 * Handles BusinessException and constructs appropriate HTTP response.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusinessException(
        BusinessException ex,
        WebRequest request) {
        log.warn("Business exception: status={} message={}", ex.getStatus().value(), ex.getMessage());

        ErrorResponse errorResponse = ErrorResponse.builder()
            .status(ex.getStatus().value())
            .error(ex.getStatus().getReasonPhrase())
            .message(ex.getMessage())
            .path(request.getDescription(false).replace("uri=", ""))
            .build();

        return new ResponseEntity<>(errorResponse, ex.getStatus());
    }


    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(
        MethodArgumentNotValidException ex,
        WebRequest request) {
        
        // Field errors first, then class-level errors that are not bound to a field.
        String message = Stream.concat(
                ex.getBindingResult().getFieldErrors().stream(),
                ex.getBindingResult().getGlobalErrors().stream())
            .map(MessageSourceResolvable::getDefaultMessage)
            .collect(Collectors.joining(", "));
        
        log.warn("Validation Error: {}", message);

        return badRequest(message, request);
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ErrorResponse> handleInvalidRequestException(
        InvalidRequestException ex,
        WebRequest request) {

        log.warn("Validation Error: {}", ex.getMessage());

        return badRequest(ex.getMessage(), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleNotReadableException(
        HttpMessageNotReadableException ex,
        WebRequest request) {

        // The parser message can echo request content, so it is not returned or logged.
        log.warn("Validation Error: unreadable request body");

        return badRequest("요청 본문의 형식이 올바르지 않습니다.", request);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPartException(
        MissingServletRequestPartException ex,
        WebRequest request) {

        String message = ex.getRequestPartName() + " 요청 항목은 필수입니다.";
        log.warn("Validation Error: {}", message);

        return badRequest(message, request);
    }
    
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleMethodValidationException(
        HandlerMethodValidationException ex,
        WebRequest request) {

        String message = ex.getParameterValidationResults().stream()
            .flatMap(result -> result.getResolvableErrors().stream())
            .map(MessageSourceResolvable::getDefaultMessage)
            .collect(Collectors.joining(", "));

        log.warn("Validation Error: {}", message);

        return badRequest(message, request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatchException(
        MethodArgumentTypeMismatchException ex,
        WebRequest request) {

        String message = ex.getName() + " 값의 형식이 올바르지 않습니다.";
        log.warn("Validation Error: {}", message);

        return badRequest(message, request);
    }

    private ResponseEntity<ErrorResponse> badRequest(String message, WebRequest request) {
        ErrorResponse errorResponse = ErrorResponse.builder()
            .status(HttpStatus.BAD_REQUEST.value())
            .error("Validation Failed")
            .message(message)
            .path(request.getDescription(false).replace("uri=", ""))
            .build();

        return new ResponseEntity<>(errorResponse, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(TooManyLoginAttemptsException.class)
    public ResponseEntity<ErrorResponse> handleTooManyLoginAttemptsException(
        TooManyLoginAttemptsException ex,
        WebRequest request) {
        
        log.warn("Too many login attempts: {}", ex.getMessage());

        ErrorResponse errorResponse = ErrorResponse.builder()
            .status(HttpStatus.TOO_MANY_REQUESTS.value())
            .error("Too Many Login Attempts")
            .message(ex.getMessage())
            .path(request.getDescription(false).replace("uri=", ""))
            .build();
        
        return new ResponseEntity<>(errorResponse, HttpStatus.TOO_MANY_REQUESTS);
    }

    /** A static or uploaded file that does not exist, or is not served by the resource handler. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(
        NoResourceFoundException ex,
        WebRequest request) {
        ErrorResponse errorResponse = ErrorResponse.builder()
            .status(HttpStatus.NOT_FOUND.value())
            .error(HttpStatus.NOT_FOUND.getReasonPhrase())
            .message("요청한 리소스를 찾을 수 없습니다.")
            .path(request.getDescription(false).replace("uri=", ""))
            .build();

        return new ResponseEntity<>(errorResponse, HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGlobalException(
        Exception ex,
        WebRequest request) {
        log.error("Unexpected error while handling {}", request.getDescription(false), ex);

        ErrorResponse errorResponse = ErrorResponse.builder()
            .status(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .error("Internal Server Error")
            .message("서버 내부 오류가 발생하였습니다.")
            .path(request.getDescription(false).replace("uri=", ""))
            .build();

        return new ResponseEntity<>(errorResponse, HttpStatus.INTERNAL_SERVER_ERROR);
    }
    
    
}
