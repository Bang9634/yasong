package com.bang9634.yasongmuseum.user.exception;

import org.springframework.http.HttpStatus;

import com.bang9634.yasongmuseum.common.exception.BusinessException;

/** Raised when a role change or deletion would leave no administrator account. */
public class LastAdministratorException extends BusinessException {
    public LastAdministratorException(String message) {
        super(message, HttpStatus.CONFLICT);
    }
}
