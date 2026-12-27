package com.bang9634.yasongmuseum.common.exception;

/**
 * Request input that fails a validation rule which cannot be expressed as a
 * Bean Validation constraint on the request DTO alone (for example, a rule
 * that depends on a path variable). Returned as a 400 "Validation Failed"
 * response, the same format as constraint violations.
 */
public class InvalidRequestException extends BusinessException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
