package com.bang9634.yasongmuseum.notice.dto;

import com.bang9634.yasongmuseum.notice.entity.NoticeCategory;
import com.bang9634.yasongmuseum.notice.entity.NoticeStatus;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Full update of a notice's editable fields.
 *
 * <p>{@code title}, {@code content} and {@code category} are required, as on
 * creation. {@code isPinned} and {@code status} are optional: when omitted or
 * {@code null}, the notice keeps its current value.
 */
@Data
public class UpdateNoticeRequest {
    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 200, message = "제목은 200자를 초과할 수 없습니다.")
    private String title;

    @NotBlank(message = "내용은 필수입니다.")
    @MaxUtf8Bytes(message = "내용이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String content;

    @NotNull(message = "카테고리는 필수입니다.")
    private NoticeCategory category;

    private Boolean isPinned;

    private NoticeStatus status;
}
