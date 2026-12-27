package com.bang9634.yasongmuseum.collection.dto;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
@AllArgsConstructor
public class CreateCollectionRequest {

    @NotBlank(message = "작품명은 필수입니다.")
    @Size(max = 200, message = "작품명은 200자를 초과할 수 없습니다.")
    private String title;

    @NotBlank(message = "제작년도는 필수입니다.")
    @Size(max = 100, message = "제작년도는 100자를 초과할 수 없습니다.")
    private String year;

    @NotBlank(message = "크기는 필수입니다.")
    @Size(max = 100, message = "크기는 100자를 초과할 수 없습니다.")
    private String size;

    @NotBlank(message = "설명은 필수입니다.")
    @MaxUtf8Bytes(message = "설명이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String description;

    @NotBlank(message = "작가명은 필수입니다.")
    @Size(max = 200, message = "작가명은 200자를 초과할 수 없습니다.")
    private String artist;

    private Boolean isPinned = false;
}
