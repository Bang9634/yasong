package com.bang9634.yasongmuseum.updatelog.dto;

import java.time.LocalDate;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;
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
public class UpdateUpdateLogRequest {
    
    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 200, message = "제목은 200자를 초과할 수 없습니다.")
    private String title;
    
    @NotBlank(message = "버전은 필수입니다.")
    @Size(max = 50, message = "버전은 50자를 초과할 수 없습니다.")
    private String version;
    
    @NotNull(message = "업데이트 날짜는 필수입니다.")
    private LocalDate updateDate;
    
    @NotBlank(message = "내용은 필수입니다.")
    @MaxUtf8Bytes(message = "내용이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String content;
}
