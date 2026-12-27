package com.bang9634.yasongmuseum.common.validation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * Class-level constraint for {@link DateRange} requests: the end date must
 * not be earlier than the start date. Equal values are accepted, and the
 * check is skipped when either date is {@code null} (required dates are
 * enforced separately with {@code @NotNull}).
 *
 * <p>The violation is reported on the {@code endDate} property so it is
 * returned like any other field error.
 */
@Documented
@Constraint(validatedBy = DateRangeValidator.class)
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidDateRange {

    String message() default "종료일은 시작일보다 빠를 수 없습니다.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
