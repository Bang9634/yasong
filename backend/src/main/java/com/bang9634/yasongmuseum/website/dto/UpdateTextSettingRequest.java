package com.bang9634.yasongmuseum.website.dto;

import com.bang9634.yasongmuseum.common.validation.MaxUtf8Bytes;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
@AllArgsConstructor
public class UpdateTextSettingRequest {

    @NotBlank(message = "설정 값은 필수입니다.")
    @MaxUtf8Bytes(message = "설정 값이 너무 깁니다. 최대 {max}바이트까지 저장할 수 있습니다.")
    private String value;
}
