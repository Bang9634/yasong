package com.bang9634.yasongmuseum.photo.dto;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PhotoRequest {

    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 200, message = "제목은 200자를 초과할 수 없습니다.")
    private String title;

    @NotBlank(message = "설명은 필수입니다.")
    @MaxUtf8Bytes(message = "설명이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String description;
}
