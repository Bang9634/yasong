package com.bang9634.yasongmuseum.notice.dto;

import com.bang9634.yasongmuseum.notice.entity.NoticeCategory;
import com.bang9634.yasongmuseum.notice.entity.NoticeStatus;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateNoticeRequest {
    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 200, message = "제목은 200자를 초과할 수 없습니다.")
    private String title;

    @NotBlank(message = "내용은 필수입니다.")
    @MaxUtf8Bytes(message = "내용이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String content;

    @NotNull(message = "카테고리는 필수입니다.")
    private NoticeCategory category;

    /** Optional; {@code null} is stored as {@code false}. */
    private Boolean isPinned = false;

    /** Optional; {@code null} is stored as {@link NoticeStatus#PUBLISHED}. */
    private NoticeStatus status = NoticeStatus.PUBLISHED;
}
