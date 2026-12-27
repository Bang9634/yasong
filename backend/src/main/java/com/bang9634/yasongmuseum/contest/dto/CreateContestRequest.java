package com.bang9634.yasongmuseum.contest.dto;

import java.time.LocalDateTime;

import com.bang9634.yasongmuseum.common.validation.DateRange;
import com.bang9634.yasongmuseum.common.validation.HttpUrl;
import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;
import com.bang9634.yasongmuseum.common.validation.ValidDateRange;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ValidDateRange
public class CreateContestRequest implements DateRange {
    
    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 200, message = "제목은 200자를 초과할 수 없습니다.")
    private String title;
    
    @NotBlank(message = "장소는 필수입니다.")
    @Size(max = 500, message = "장소는 500자를 초과할 수 없습니다.")
    private String location;
    
    @NotBlank(message = "주최자는 필수입니다.")
    @Size(max = 1000, message = "주최자는 1000자를 초과할 수 없습니다.")
    private String host;
    
    @NotBlank(message = "설명은 필수입니다.")
    @MaxUtf8Bytes(message = "설명이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String description;
    
    @NotBlank(message = "공고 URL은 필수입니다.")
    @HttpUrl(message = "공고 URL은 http:// 또는 https://로 시작하는 {max}자 이하의 주소여야 합니다.")
    private String announcementUrl;
    
    @NotNull(message = "시작일은 필수입니다.")
    private LocalDateTime startDate;
    
    @NotNull(message = "종료일은 필수입니다.")
    private LocalDateTime endDate;
}
