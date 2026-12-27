package com.bang9634.yasongmuseum.user.bootstrap;

import java.io.Console;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import com.bang9634.yasongmuseum.common.config.PasswordEncodingConfiguration;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

import jakarta.validation.Validator;

public final class AdminBootstrapCommand {
    public static final String OPTION = "--bootstrap-admin";
    /** Name of the property source holding this command's settings; startup validation detects the mode by it. */
    public static final String PROPERTY_SOURCE_NAME = "admin-bootstrap";

    private AdminBootstrapCommand() {
    }

    public static int run(String[] args) {
        Console console = System.console();
        if (args.length != 1 || !OPTION.equals(args[0])) {
            System.err.println("관리자 초기화에는 --bootstrap-admin만 지정하세요. 계정 정보는 인자로 받지 않습니다.");
            return 2;
        }
        if (console == null) {
            System.err.println("관리자 초기화에는 대화형 터미널이 필요합니다. SSH에서는 -t를 사용하세요.");
            return 2;
        }
        char[] password = null;
        char[] confirmation = null;
        try (ConfigurableApplicationContext context = startContext(System.getenv())) {
            AdminBootstrapService service = context.getBean(AdminBootstrapService.class);
            if (service.hasAdministrator()) {
                console.printf("이미 관리자가 존재합니다. 기존 계정은 변경하지 않습니다.%n");
                return 1;
            }
            console.printf("최초 관리자 생성 — 기존 계정은 변경하지 않습니다.%n");
            String username = console.readLine("아이디 (3~50자): ");
            String email = console.readLine("이메일: ");
            String name = console.readLine("이름: ");
            password = console.readPassword("비밀번호 (12자 이상, UTF-8 72바이트 이하): ");
            confirmation = console.readPassword("비밀번호 확인: ");
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) {
                console.printf("비밀번호 확인이 일치하지 않거나 입력이 취소되었습니다.%n");
                return 1;
            }
            service.create(new AdminBootstrapService.Details(username, email, name), password);
            console.printf("관리자 계정을 생성했습니다.%n");
            return 0;
        } catch (AdminBootstrapService.Rejected error) {
            console.printf("%s%n", error.getMessage());
            return 1;
        } catch (Exception error) {
            // Connection/SQL exceptions can contain credentials. Never print them in this command.
            console.printf("관리자 초기화에 실패했습니다. DB 접속 설정과 스키마 준비 상태를 확인하세요.%n");
            return 1;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (confirmation != null) Arrays.fill(confirmation, '\0');
        }
    }

    static ConfigurableApplicationContext startContext(Map<String, String> variables) {
        Map<String, Object> settings = new HashMap<>();
        for (String key : new String[] {"DB_URL", "DB_USERNAME", "DB_PASSWORD"}) {
            if (variables.get(key) == null || variables.get(key).isBlank()) {
                throw new AdminBootstrapService.Rejected("DB_URL, DB_USERNAME, DB_PASSWORD를 명시적으로 설정하세요.");
            }
        }
        if (!variables.get("DB_URL").startsWith("jdbc:mysql://")) {
            throw new AdminBootstrapService.Rejected("관리자 초기화에는 명시적인 MySQL DB 주소가 필요합니다.");
        }
        settings.put("spring.datasource.url", variables.get("DB_URL"));
        settings.put("spring.datasource.username", variables.get("DB_USERNAME"));
        settings.put("spring.datasource.password", variables.get("DB_PASSWORD"));
        settings.put("spring.datasource.hikari.maximum-pool-size", 2);
        settings.put("spring.datasource.hikari.minimum-idle", 0);
        settings.put("spring.datasource.hikari.connection-timeout", 10000);
        settings.put("spring.config.name", "admin-bootstrap");
        settings.put("spring.main.web-application-type", "none");
        settings.put("spring.main.lazy-initialization", false);
        settings.put("spring.jpa.hibernate.ddl-auto", "validate");
        settings.put("spring.jpa.show-sql", false);
        settings.put("spring.jpa.properties.hibernate.show_sql", false);
        settings.put("spring.flyway.enabled", false);
        settings.put("logging.level.root", "OFF");
        settings.put("logging.file.name", "");
        settings.put("logging.file.path", "");
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, settings));
        SpringApplication application = new SpringApplication(BootstrapConfiguration.class);
        application.setEnvironment(environment);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setRegisterShutdownHook(false);
        return application.run();
    }

    // No component stereotype: normal application scanning must never register this configuration.
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = User.class)
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    @Import(PasswordEncodingConfiguration.class)
    static class BootstrapConfiguration {
        @Bean
        AdminBootstrapService adminBootstrapService(UserRepository users, PasswordEncoder encoder,
                Validator validator, DataSource dataSource, PlatformTransactionManager manager) {
            return new AdminBootstrapService(users, encoder, validator, dataSource, manager);
        }
    }
}
