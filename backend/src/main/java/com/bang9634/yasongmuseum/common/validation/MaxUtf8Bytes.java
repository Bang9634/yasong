package com.bang9634.yasongmuseum.common.validation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * The annotated string must fit in {@link #max()} bytes when encoded as UTF-8.
 *
 * <p>MySQL {@code TEXT} columns are limited by bytes rather than characters,
 * so a character count alone cannot guarantee that a value fits.
 * {@code null} is treated as valid.
 */
@Documented
@Constraint(validatedBy = MaxUtf8BytesValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface MaxUtf8Bytes {

    /** Byte capacity of a MySQL {@code TEXT} column. */
    int TEXT_COLUMN = 65_535;

    String message() default "입력값이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.";

    int max() default TEXT_COLUMN;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
