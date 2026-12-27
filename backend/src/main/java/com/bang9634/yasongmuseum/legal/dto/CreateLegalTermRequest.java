package com.bang9634.yasongmuseum.legal.dto;

import java.time.LocalDateTime;

import com.bang9634.yasongmuseum.legal.entity.TermType;

import com.bang9634.yasongmuseum.common.validation.DateRange;
import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;
import com.bang9634.yasongmuseum.common.validation.ValidDateRange;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ValidDateRange
public class CreateLegalTermRequest implements DateRange {
    
    @NotNull(message = "타입은 필수입니다.")
    private TermType type;
    
    @NotBlank(message = "버전은 필수입니다.")
    @Size(max = 50, message = "버전은 50자를 초과할 수 없습니다.")
    private String version;
    
    @NotBlank(message = "내용은 필수입니다.")
    @MaxUtf8Bytes(message = "내용이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String content;
    
    @NotNull(message = "시작일은 필수입니다.")
    private LocalDateTime startDate;
    
    private LocalDateTime endDate;
}
