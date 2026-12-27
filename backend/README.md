# Backend

[프로젝트 소개·설치·실행](../README.md) · [운영 배포](../deployment/README.md)

Java 21 / Spring Boot 4 기반 REST API입니다. Spring Security와 JWT로 인증·권한을 처리하며, MySQL 스키마는 Flyway로 관리합니다.

## 구조

`src/main/java/com/bang9634/yasongmuseum/` 아래에 도메인별로 구성되어 있습니다.

| 영역 | 책임 |
| --- | --- |
| auth · user | 로그인, 사용자·권한 관리 |
| notice · collection · exhibition · contest · photo | 공지·소장품·전시·공모전·사진 |
| website · legal · updatelog · analytics | 사이트 설정·약관·업데이트·통계 |
| common | 공통 응답·예외, 인증, 파일 경로·저장 처리 |

DB 변경은 `src/main/resources/db/migration/`, Java 테스트는 `src/test/java/`에 있습니다. 이미 적용한 마이그레이션은 수정하지 않고 새 파일로 변경을 추가합니다.

## API 안내

| 구분 | 경로 예시 |
| --- | --- |
| 로그인·사용자 등록 | `/api/auth/login`, `/api/auth/signup` |
| 현재 사용자 | `/api/users/me` |
| 공개 콘텐츠 | `/api/notices`, `/api/collections`, `/api/exhibitions`, `/api/contests`, `/api/photos` |
| 콘텐츠 관리 | `/api/management/**` |
| 사용자·통계 관리 | `/api/admin/users`, `/api/admin/analytics` |

운영자 기능은 역할별 접근 권한을 요구합니다. 실제 요청·응답과 권한은 각 도메인의 `controller/`, `dto/` 및 [SecurityConfig](src/main/java/com/bang9634/yasongmuseum/common/config/SecurityConfig.java)를 기준으로 확인합니다.

## 개발 DB

새 개발 환경이라면 MySQL 관리자 계정으로 접속해 아래와 같이 준비합니다. `REPLACE_WITH_LOCAL_PASSWORD`는 실행 전에 자신의 개발용 비밀번호로 바꾸고, 기존 계정/DB가 있다면 재생성하지 않습니다.

```sql
CREATE DATABASE yasongmuseum CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'yasongmuseum'@'localhost' IDENTIFIED BY 'REPLACE_WITH_LOCAL_PASSWORD';
GRANT ALL PRIVILEGES ON yasongmuseum.* TO 'yasongmuseum'@'localhost';
```

이 접속 정보를 로컬 properties에 입력합니다. DB가 다른 서버에 있다면 실제 주소와 접속 허용 정책에 맞게 계정을 준비합니다.

## 설정

- 공통값: [application.properties](src/main/resources/application.properties)
- 로컬: [로컬 설정 예시](src/main/resources/application-local.properties.example)를 복사해 사용. 루트의 실행 스크립트가 외부 설정으로 읽습니다.
- 운영: [application-prod.properties](src/main/resources/application-prod.properties)가 환경변수를 참조하며, 서버 systemd가 `.env`를 읽습니다. [운영 환경변수 예시](.env.example)는 로컬 자동 로딩 파일이 아닙니다.
- IDE/Maven에서 직접 실행할 때는 `local` 프로필, `SPRING_CONFIG_ADDITIONAL_LOCATION=file:/절대경로/application-local.properties`, `FILE_UPLOAD_DIR=/절대경로/uploads` 및 필요한 JWT 키를 지정합니다.

통계 기능의 선택 설정은 `google.analytics.property-id`, `google.analytics.credentials-path`입니다. 운영에서는 각각 `GA_PROPERTY_ID`, `GA_CREDENTIALS_PATH`에 대응합니다. [Google Analytics 설정 안내](GOOGLE_ANALYTICS_SETUP.md)를 참고하고 자격증명 JSON은 저장소 밖에 둡니다.

## 업로드 파일 검사

업로드 파일은 저장하기 전에 확장자뿐 아니라 실제 내용을 확인합니다. 검사에 실패하면 디스크에 아무것도 쓰지 않으며 기존 파일도 그대로 둡니다.

- 이미지(jpg, jpeg, png, gif, webp): 파일 시그니처로 형식을 확인하고, 픽셀을 디코딩하지 않고 헤더에서 가로·세로 크기를 읽습니다. 허용된 다른 이미지 형식이 확장자와 다르게 붙어 있으면(예: PNG 내용의 `.jpg`) 실제 형식의 확장자로 저장합니다.
- `file.upload.max-image-pixels` (기본 `50000000`): 허용하는 최대 화소 수(가로×세로). GIF는 첫 프레임과 전체 캔버스 중 큰 값을 봅니다.
- 문서: pdf는 `%PDF-`, docx·xlsx·pptx·hwpx·zip은 ZIP, doc·xls·ppt·hwp는 OLE 복합 문서 시그니처로 시작해야 합니다. 압축 내부는 열어 보지 않습니다. txt는 NUL 등 제어 문자가 있으면 거부합니다(UTF-16 텍스트 포함).
- 첨부파일의 Content-Type은 클라이언트가 보낸 값이 아니라 검사 후 저장한 확장자로 정합니다.

## 첨부파일 저장 위치와 제공

공지·공모전 첨부파일은 다운로드 API(`/api/files/attachments/{id}`, `/api/files/contest-attachments/{id}`)로만 제공합니다. 이 API는 상위 게시글의 조회 규칙을 따릅니다. 응답의 첨부 정보에는 저장 경로(`fileUrl`)를 담지 않고 `downloadUrl`만 담습니다.

- 새 첨부파일은 업로드 루트의 `private/notices/`, `private/contests/`에 저장합니다. DB에는 다른 업로드와 같은 `/uploads/private/...` 형식의 저장 참조가 남으므로 삭제, 참조 확인, 고아 파일 보고서가 같은 방식으로 동작합니다.
- 이전에 저장된 첨부파일(`notices/notice-attachment-*`, `contests/contest-attachment-*` 등)은 옮기지 않습니다.
- 공개 `/uploads/**` 핸들러는 `private/` 아래 파일과 첨부 접두사(`notice-attachment-`, `contest-attachment-`)로 시작하는 파일에 404를 응답합니다. 이전 첨부 저장 위치인 `notices/`, `contests/` 아래 파일은 추가로 `notice_attachments`·`contest_attachments`에 기록된 파일 이름과 대조하며, 이 조회에 실패하면 404를 응답합니다. 본문·대표 이미지는 계속 `/uploads/...`로 제공됩니다.
- DB 조회는 `notices/`, `contests/` 아래 파일 요청에만 하며 결과를 캐시하지 않습니다. 그 밖의 이미지는 DB 없이 판정합니다. 없는 업로드 경로도 404로 응답합니다.

## 업로드 파일 정리

이미지·첨부의 저장, 교체, 삭제는 DB 트랜잭션 결과에 맞춰 파일을 정리합니다. 새 파일은 롤백되면 지우고, 이전 파일은 커밋된 뒤 다른 데이터나 본문이 참조하지 않을 때만 지웁니다. 삭제 예정 파일은 같은 트랜잭션에서 `pending_file_deletions` 테이블에 기록되고, 유예 시간이 지난 뒤 주기 작업이 참조를 다시 확인하여 지웁니다. 유예 시간 동안 저장되는 공지 본문이나 약력 JSON 같은 새 참조는 보호됩니다. 삭제에 실패하거나 서버가 중단되어도 기록이 남아 다시 시도합니다.

- `file.cleanup.delete-delay` (기본 `PT10M`): 커밋 후 파일 삭제까지의 유예 시간.
- `file.cleanup.retry-interval` (기본 `PT5M`): 재시도 작업 실행 주기. 행별 대기 시간은 실패할 때마다 1분부터 두 배씩 늘어나 최대 6시간입니다.
- `file.cleanup.scheduler-enabled` (기본 `true`): 재시도 작업 사용 여부.
- 10회 실패한 행은 더 이상 시도하지 않고 남겨 둡니다. `attempts`가 10인 행이 있으면 해당 경로의 권한과 상태를 확인합니다.
- 공지 본문 편집기로 올린 이미지는 저장 시점에 연결된 레코드가 없으므로 이 정리 대상이 아닙니다.

고아 파일 점검은 `GET /api/admin/files/orphans?graceDays=7`(ADMIN)로 실행합니다. 이 점검은 목록만 보여 주고 파일을 삭제하지 않습니다. 다음 파일은 결과에서 제외합니다.

- 유예 기간(1~3650일, 기본 7일)보다 최근에 수정된 파일
- 삭제 대기 중인 파일
- 저장된 URL이나 본문(공지·약관·업데이트 기록·설명)이 참조하는 파일

결과에는 최대 500개 경로가 나오며 전체 개수는 `orphanFiles`에 있습니다. 실제 정리가 필요하면 업로드와 DB를 함께 백업한 뒤 별도로 검토합니다.

## 최초 관리자 준비

새 DB의 스키마를 준비한 뒤 서버 터미널에서 관리자 초기화 명령을 실행합니다. 계정 정보는 대화형으로 입력하며, 비밀번호는 기존 로그인과 같은 BCrypt 설정으로 저장합니다. 기존 ADMIN이 있으면 생성하지 않고 기존 계정을 보존합니다. [최초 관리자 생성 절차](../deployment/guides/production.md#최초-관리자-생성)를 참고하세요.

## 빌드와 테스트

프런트까지 포함하는 빌드는 저장소 루트에서 `./scripts/build.sh`로 수행합니다. `mvn package`만 실행하면 프런트 빌드가 갱신되지 않습니다. 산출물은 `target/yasong-art-gallery.jar`입니다.

DB 없이 실행 가능한 파일 경로·다운로드 단위 테스트 예시입니다. 아래 명령은 `backend/` 기준입니다.

```bash
./mvnw -Dtest=UploadStoragePathsTest,FileDownloadControllerTest test
```

전체 통합 테스트는 MySQL이 필요합니다. 개발 DB 없이 CI와 같은 조건으로 실행하려면 저장소 루트에서 `./scripts/test-backend.sh`를 사용합니다. 일회용 MySQL 컨테이너를 만들고 테스트 후 삭제하며, 추가 인자는 Maven에 전달합니다(예: `-Dtest=FileCleanupIntegrationTest`). 프로필·수명·정리 정책은 [루트 README](../README.md#테스트)에 있습니다. CI는 MySQL 8.4를 별도로 생성하며, 운영 DB나 자격증명은 사용하지 않습니다.

관리자 초기화 통합 테스트는 CI에서 `BOOTSTRAP_INTEGRATION_TESTS=true`로 실행합니다. 로컬에서는 `./scripts/test-backend.sh`가 이 환경을 준비합니다. 직접 실행할 때는 새 일회용 MySQL과 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, 테스트용 `JWT_SECRET`을 명시적으로 준비합니다. 이 테스트는 loopback의 `yasongmuseum_ci` 또는 `yasong_bootstrap_test_`로 시작하는 전용 DB만 허용하며, 테스트가 만든 계정 데이터를 정리합니다. 운영·일반 개발 DB를 사용하지 않습니다.

파일 교체 통합 테스트는 CI에서 `FILE_INTEGRATION_TESTS=true`로 실행합니다. 같은 환경변수 준비가 필요하고, loopback의 `yasongmuseum_ci` 또는 `yasong_file_test_`로 시작하는 전용 DB만 허용합니다. 업로드 파일은 테스트용 임시 디렉터리에만 만들며 실제 `uploads/`는 사용하지 않습니다.

CI는 패키징 후 `BOOTSTRAP_CLI_TESTS=true`로 실제 JAR의 대화형 입력·생성·재실행과 정상 서버 재시작 후 로그인을 검사합니다. 이 검사는 새 전용 DB에서 한 번 실행하며 생성한 계정은 일회용 DB와 함께 폐기합니다.

## Java 편집기 오류

`Flexible Constructor Bodies` 또는 Java 25 요구 오류가 표시되면 먼저 JDK 21에서 `./mvnw clean compile`로 실제 컴파일 결과를 확인합니다. 위 명령은 `backend/` 기준입니다. 컴파일은 성공하고 IDE에만 오류가 남으면 Java 확장과 Lombok의 호환성을 점검하고 언어 서버 작업 공간을 정리합니다.

2026-10-16에는 VS Code Java 확장 1.57.0과 포함된 Lombok 조합에서 관련 문제가 확인되었습니다. [공식 이슈](https://github.com/redhat-developer/vscode-java/issues/4521)와 현재 설치 버전의 수정 여부를 확인하세요. 과거 우회 버전으로 무조건 내리거나, 편집기 오류를 없애려고 프로젝트의 Java 버전을 25로 올리지 않습니다.
