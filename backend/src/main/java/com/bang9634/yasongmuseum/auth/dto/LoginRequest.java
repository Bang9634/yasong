package com.bang9634.yasongmuseum.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class LoginRequest {
    
    // Matches users.username VARCHAR(50); also bounds attempt-tracking keys and login log rows.
    @NotBlank(message = "아이디는 필수입니다.")
    @Size(max = 50, message = "아이디는 50자 이하여야 합니다.")
    private String username;

    // BCrypt only uses the first 72 bytes; 128 characters leaves room without accepting huge bodies.
    @NotBlank(message = "비밀번호는 필수입니다.")
    @Size(max = 128, message = "비밀번호는 128자 이하여야 합니다.")
    private String password;
}
