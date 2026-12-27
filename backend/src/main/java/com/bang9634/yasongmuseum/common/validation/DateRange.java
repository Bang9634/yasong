package com.bang9634.yasongmuseum.common.validation;

import java.time.LocalDateTime;

/**
 * A request that carries a start and an end date checked by {@link ValidDateRange}.
 */
public interface DateRange {

    LocalDateTime getStartDate();

    LocalDateTime getEndDate();
}
