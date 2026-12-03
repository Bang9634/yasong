package com.bang9634.yasongmuseum.user.bootstrap;

import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;

import javax.sql.DataSource;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Only registered by the explicit, non-web bootstrap command. */
public class AdminBootstrapService {
    private static final String LOCK_NAME = "CONCAT('yasong-admin-bootstrap:', MD5(DATABASE()))";
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final Validator validator;
    private final DataSource dataSource;
    private final TransactionTemplate transaction;

    public AdminBootstrapService(UserRepository users, PasswordEncoder encoder, Validator validator,
            DataSource dataSource, PlatformTransactionManager manager) {
        this.users = users;
        this.encoder = encoder;
        this.validator = validator;
        this.dataSource = dataSource;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean hasAdministrator() {
        return users.existsByRole(UserRole.ADMIN);
    }

    public void create(Details details, char[] password) {
        if (details == null || !validator.validate(details).isEmpty()) {
            throw new Rejected("계정 정보의 형식이나 길이를 확인하세요.");
        }
        validatePassword(password);

        // A dedicated connection holds the MySQL lock until AFTER the JPA transaction commits.
        // Releasing it inside the transaction would let another process pass the ADMIN check.
        try (Connection connection = dataSource.getConnection()) {
            if (!lockResult(connection, "SELECT GET_LOCK(" + LOCK_NAME + ", 0)")) {
                throw new Rejected("다른 관리자 초기화 작업이 실행 중입니다.");
            }
            try {
                transaction.executeWithoutResult(status -> {
                    if (users.existsByRole(UserRole.ADMIN)) {
                        throw new Rejected("이미 관리자가 존재합니다. 기존 계정은 변경하지 않습니다.");
                    }
                    if (users.existsByUsername(details.username()) || users.existsByEmail(details.email())) {
                        throw new Rejected("이미 등록된 아이디 또는 이메일입니다. 기존 계정은 변경하지 않습니다.");
                    }
                    User user = new User();
                    user.setUsername(details.username());
                    user.setEmail(details.email());
                    user.setName(details.name());
                    user.setPassword(encoder.encode(CharBuffer.wrap(password)));
                    user.setRole(UserRole.ADMIN);
                    users.saveAndFlush(user);
                });
            } finally {
                if (!lockResult(connection, "SELECT RELEASE_LOCK(" + LOCK_NAME + ")")) {
                    throw new Rejected("초기화 잠금을 해제하지 못했습니다. 재실행 전에 계정 상태를 확인하세요.");
                }
            }
        } catch (SQLException error) {
            throw new Rejected("DB 연결 또는 초기화 잠금 처리에 실패했습니다.");
        }
    }

    private boolean lockResult(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql); ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) == 1 && !result.wasNull();
        }
    }

    private void validatePassword(char[] password) {
        if (password == null || Character.codePointCount(password, 0, password.length) < 12 || CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace)) {
            throw new Rejected("비밀번호는 공백만으로 구성할 수 없으며 12자 이상이어야 합니다.");
        }
        byte[] bytes = new String(password).getBytes(StandardCharsets.UTF_8);
        try {
            if (bytes.length > 72) {
                throw new Rejected("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.");
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public record Details(
            @NotBlank @Size(min = 3, max = 50) String username,
            @NotBlank @Email @Size(max = 100) String email,
            @NotBlank @Size(max = 50) String name) {
    }

    public static class Rejected extends RuntimeException {
        public Rejected(String message) {
            super(message);
        }
    }
}
