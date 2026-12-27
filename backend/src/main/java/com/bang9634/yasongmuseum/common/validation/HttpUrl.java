package com.bang9634.yasongmuseum.common.validation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * The annotated string must be an absolute {@code http} or {@code https} URL
 * no longer than {@link #max()} characters.
 *
 * <p>{@code null} and empty strings are treated as valid so that optional
 * fields can be left empty; combine with {@code @NotBlank} for required URLs.
 */
@Documented
@Constraint(validatedBy = HttpUrlValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface HttpUrl {

    String message() default HttpUrls.MESSAGE;

    int max() default HttpUrls.MAX_LENGTH;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
