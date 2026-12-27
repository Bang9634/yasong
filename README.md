# Yasong

야송 이원좌 화백의 작품과 관련 공모전 및 전시 정보를 제공하고, 운영자가 콘텐츠를 관리하는 웹사이트입니다. React 프런트엔드와 Spring Boot 백엔드를 하나의 저장소에서 관리하며, 통합 빌드 결과를 실행 가능한 JAR로 배포합니다.

서비스: [yasong.co.kr](https://yasong.co.kr) · 저장소: [Bang9634/yasong](https://github.com/Bang9634/yasong)

본 서비스는 정보 제공과 연구·포트폴리오를 목적으로 개인이 비영리로 운영하는 디지털 아카이브이며, 군립 청송야송미술관의 공식 홈페이지가 아닙니다. 자세한 내용은 [이용약관](https://yasong.co.kr/legal/terms)을 참고해 주세요.

## 주요 기능

- 미술관·작가 소개, 소장품·전시·공모전·사진 자료 조회
- 공지사항과 첨부파일, 약관 및 업데이트 내역 제공
- 운영자 콘텐츠·이미지 관리, 사용자·권한 관리
- Google Analytics 기반 관리자 통계 조회: 별도 자격증명 설정 필요

## 프로젝트 구조

| 경로 | 역할 |
| --- | --- |
| [frontend/](frontend/README.md) | React 18 · Vite 6 · Tailwind CSS 4 |
| [backend/](backend/README.md) | Java 21 · Spring Boot 4 · MySQL · Flyway |
| [deployment/](deployment/README.md) | Ubuntu · systemd 배포와 운영 |
| scripts/ | 로컬 실행, 통합 빌드, 패키지 검사 |
| tests/ | Python 기반 실행·배포 스크립트 테스트 |
| .github/workflows/ | GitHub Actions 빌드·테스트·수동 운영 배포 |

## 설치와 로컬 실행

**필수 환경:** JDK 21, Node.js 22, Python 3, MySQL, Git, OpenSSL. MySQL은 CI와 같은 8.4 사용을 권장합니다. Maven은 저장소의 Wrapper를 사용합니다. 개발 DB 없이 백엔드 테스트만 실행하려면 Docker가 필요합니다([테스트](#테스트)).

### 1. 소스와 개발 DB 준비

```bash
git clone https://github.com/Bang9634/yasong.git
cd yasong
```

nvm을 사용한다면 `nvm install`과 `nvm use`로 Node.js 버전을 맞춥니다. MySQL에는 개발용 `yasongmuseum` DB와 해당 DB에 테이블·인덱스를 생성/변경할 수 있는 개발 계정을 준비합니다. [개발 DB 준비 예시](backend/README.md#개발-db)를 참고하세요. 테이블 변경은 Flyway가 수행합니다. 운영 DB를 로컬 개발이나 테스트에 사용하지 않습니다.

### 2. 로컬 설정 준비

```bash
cp -n backend/src/main/resources/application-local.properties.example backend/src/main/resources/application-local.properties
```

복사한 파일의 DB 주소·계정·비밀번호를 개발 환경에 맞춥니다. `jwt.secret=${JWT_SECRET}` 설정은 유지합니다. JWT 키는 모든 프로필에서 시작 시 검사하며, 비어 있거나 표준 Base64가 아니거나 디코딩 결과가 32바이트 미만이면 백엔드가 시작되지 않습니다. 기존 로컬 파일은 덮어쓰지 않으며, 설정 파일과 실제 비밀값은 커밋하지 않습니다.

### 3. 백엔드와 프론트엔드 실행

첫 번째 터미널에서 저장소 루트 기준으로 실행합니다.

```bash
export SPRING_PROFILES_ACTIVE=local
export JWT_SECRET="$(openssl rand -base64 64 | tr -d '\n')"
./scripts/dev-backend.sh
```

다른 터미널에서 실행합니다.

```bash
cd frontend
npm ci
npm run dev
```

[http://localhost:5173](http://localhost:5173)에 접속합니다. 백엔드는 기본적으로 `http://localhost:8080`에서 실행됩니다.

### 4. 통합 빌드 확인

개발 DB가 실행 중이고 위의 로컬 프로필·JWT 환경변수가 설정된 터미널에서, 기존 백엔드를 종료한 뒤 저장소 루트 기준으로 실행합니다.

```bash
./scripts/build.sh
./scripts/run-local.sh
```

빌드·Java 테스트·패키지 검사를 통과하면 `backend/target/yasong-art-gallery.jar`가 생성됩니다. 통합 실행은 [http://localhost:8080](http://localhost:8080)에서 확인하며, 별도 프런트 개발 서버는 필요하지 않습니다. 프런트 빌드 파일을 백엔드에 수동 복사하지 않습니다.

## 테스트

| 대상 | 명령(저장소 루트 기준) | 필요 조건 |
| --- | --- | --- |
| 백엔드 전체 | `./scripts/test-backend.sh` | Docker, JDK 21, OpenSSL |
| 백엔드 일부 | `./scripts/test-backend.sh -Dtest=FileCleanupIntegrationTest` | 같음 |
| 프런트엔드 | `cd frontend && npm ci && npm test` (Vitest) | Node.js 22 |
| 실행·배포 스크립트 | `python3 -m unittest discover -s tests -v` | Python 3, 배포 테스트는 Linux의 `flock` 등 |
| 통합 빌드 | `./scripts/build.sh` | 개발 DB와 로컬 설정 또는 CI와 같은 DB 환경변수 |

`scripts/test-backend.sh`는 개발·운영 DB 자격증명 없이 CI와 같은 조건으로 백엔드 테스트를 실행합니다.

- **DB 수명:** 실행마다 `yasong-test-db-<임의값>` 이름의 `mysql:8.4` 컨테이너를 새로 만들고 `127.0.0.1`의 빈 포트에만 연결합니다. 데이터는 컨테이너 내부 tmpfs에만 있으며, 테스트 성공·실패·중단(Ctrl-C, SIGTERM) 모두 종료 시 컨테이너를 삭제합니다. 중단 신호는 실행 중인 Maven과 테스트 JVM에 전달한 뒤 정리합니다. 업로드 테스트 파일도 임시 디렉터리에 만들고 함께 삭제합니다.
- **테스트 프로필:** CI와 같이 `SPRING_PROFILES_ACTIVE=prod`, `yasongmuseum_ci` DB, 실행마다 새로 만든 DB 비밀번호와 테스트 전용 `JWT_SECRET`을 사용하고 `BOOTSTRAP_INTEGRATION_TESTS`, `AUTH_INTEGRATION_TESTS`, `FILE_INTEGRATION_TESTS`를 켭니다.
- **격리:** `application-local.properties`와 `.env`를 읽지 않습니다. 호출한 셸의 `SPRING_*`, `DB_*`, `JWT_SECRET`과 `-D` 속성을 전달할 수 있는 `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, `_JAVA_OPTIONS`, `MAVEN_OPTS`, `MAVEN_ARGS`는 제거합니다(필요한 JVM 옵션은 스크립트 실행 시 적용되지 않습니다). DB·프로필·설정 위치를 바꾸는 Maven 인자(`-Dspring.datasource.*`, `-Dspring.profiles.*`, `-DargLine` 등)와 그런 값을 담은 `backend/.mvn/jvm.config`·`maven.config`는 거부합니다.
- **옵션:** 나머지 인자는 `./mvnw -B test` 뒤에 그대로 전달합니다. `--port PORT`로 포트를 고정하고, `--keep-db`로 디버깅용 컨테이너를 남길 수 있습니다. 남긴 컨테이너는 출력된 `docker rm -f -v <이름>`으로 직접 삭제합니다. 비정상 종료로 남은 컨테이너는 `docker ps -a --filter label=yasong.test-db=true`로 찾습니다.

스크립트 없이 `backend/`에서 `./mvnw test`만 실행하면 기본 `local` 프로필이 적용되어, Spring 컨텍스트를 띄우는 테스트가 `application-local.properties`의 개발 DB에 접속하고 환경변수로 켜는 통합 테스트는 건너뜁니다. 개발 DB에 테스트 데이터를 남기지 않으려면 스크립트를 사용합니다. 버그를 수정할 때는 해당 동작의 회귀 테스트를 같은 변경에 추가합니다.

CI는 이 스크립트를 쓰지 않고 GitHub Actions 서비스 컨테이너로 같은 조건의 MySQL을 만들며, 패키징 후 JAR smoke test를 별도로 수행합니다.

## 환경설정과 업로드

| 구분 | 설정 위치 | 적용 시점 |
| --- | --- | --- |
| 로컬 백엔드 | `backend/src/main/resources/application-local.properties`와 환경변수 | 백엔드 시작 |
| 운영 백엔드 | 서버의 `.env`를 systemd가 읽음 | 서비스 시작 |
| 프런트엔드 | `frontend/.env.development`, `.env.production`, 모드별 로컬 설정 | 개발 서버 시작·빌드 |

`.env.example`은 참고용이며 직접 읽히지 않습니다. 로컬 실행 스크립트도 루트나 백엔드의 `.env`를 자동으로 읽지 않습니다. `VITE_*`는 브라우저에 공개되는 설정이므로 비밀값을 넣지 않습니다.

로컬 스크립트의 업로드 저장소는 저장소 루트의 `uploads/`입니다. 다른 위치는 `FILE_UPLOAD_DIR` 절대 경로로 지정합니다. 업로드 데이터는 Git이나 JAR에 포함하지 않으며 별도로 백업해야 합니다. 공지·공모전 첨부파일은 업로드 저장소의 `private/` 아래에 저장되며 다운로드 API로만 제공됩니다([백엔드 안내](backend/README.md#첨부파일-저장-위치와-제공)).

## 배포와 문서

main 푸시와 PR은 빌드·테스트를 수행합니다. 운영 배포는 **Actions → Build and deploy → Run workflow → main → deploy 체크**로 시작합니다. 서버 설정은 [배포 안내](deployment/README.md)를 따릅니다.

- [백엔드 구조와 설정](backend/README.md)
- [프런트엔드 구조와 설정](frontend/README.md)
- [버전별 변경 내역 · GitHub Releases](https://github.com/Bang9634/yasong/releases)
- [1.6.0까지의 변경 기록](CHANGELOG.md)
- [서버 준비·배포·복구](deployment/guides/production.md)
- [Java 개발 환경 문제 해결](backend/README.md#java-편집기-오류)
- [AI 작업 지침](AGENTS.md)

프런트엔드와 백엔드의 기존 Git 커밋 이력은 모노레포 통합 과정에서 보존했습니다.

## 라이선스와 출처

별도 표기가 없는 프로젝트 소스코드와 개발 문서는 [MIT License](LICENSE)를 따릅니다. 작품 이미지·사진·로고 등 콘텐츠에는 이 라이선스를 일괄 적용하지 않습니다. 외부 코드와 라이브러리는 각각의 라이선스를 따르며, UI 코드 출처는 [프런트엔드 README](frontend/README.md#라이선스)에 있습니다.
