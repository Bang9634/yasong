package com.bang9634.yasongmuseum.exhibition.dto;

import com.bang9634.yasongmuseum.common.validation.DateRange;
import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;
import com.bang9634.yasongmuseum.common.validation.ValidDateRange;
import com.bang9634.yasongmuseum.exhibition.entity.ExhibitionType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Getter
@NoArgsConstructor
@AllArgsConstructor
@ValidDateRange
public class UpdateExhibitionRequest implements DateRange {

    @NotBlank(message = "전시명은 필수입니다.")
    @Size(max = 200, message = "전시명은 200자를 초과할 수 없습니다.")
    private String title;

    @NotBlank(message = "장소는 필수입니다.")
    @Size(max = 500, message = "장소는 500자를 초과할 수 없습니다.")
    private String location;

    @NotBlank(message = "설명은 필수입니다.")
    @MaxUtf8Bytes(message = "설명이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String description;

    @NotNull(message = "전시 종류는 필수입니다.")
    private ExhibitionType type;

    @NotNull(message = "시작일은 필수입니다.")
    private LocalDateTime startDate;

    @NotNull(message = "종료일은 필수입니다.")
    private LocalDateTime endDate;
}
