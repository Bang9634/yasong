# 서버 준비와 운영

[배포 안내](../README.md) · [프로젝트 메인 안내](../../README.md)

Ubuntu/systemd 기반 JAR 배포의 상세 절차입니다. 셸 명령은 별도 표기가 없으면 Ubuntu 서버의 관리자 계정에서 실행합니다. `deployment/` 상대 경로를 사용하는 명령은 현재 저장소의 해당 파일을 서버에 전달한 상태를 전제로 합니다. 기존 서버의 환경파일·서비스·DB는 먼저 확인하며 재생성하지 않습니다.

## 1. 운영 설정 확인 (최초 1회)

저장소의 배포 설정은 아래 경로와 이름을 기준으로 합니다. 실제 서버가 다르면 workflow, deploy.sh, systemd 파일을 함께 조정하세요.

| 항목 | 값 |
| --- | --- |
| 실행 및 SSH 배포 계정 | yasong-art-gallery |
| 서비스 | yasong-art-gallery.service |
| 앱 디렉토리 | /home/yasong-art-gallery |
| 비밀 설정 | /home/yasong-art-gallery/.env |
| 실행 JAR | /home/yasong-art-gallery/yasong-art-gallery.jar |
| 업로드 파일 | /home/yasong-art-gallery/uploads |
| Nginx upstream | 127.0.0.1:8080 |

unit은 FILE_UPLOAD_DIR를 위 업로드 절대 경로로 지정합니다. 서버 .env의 FILE_UPLOAD_DIR로 변경할 수 있습니다. 공개 URL은 `/uploads/...`로 동일하고 기존 파일/DB URL을 이동·수정할 필요는 없습니다. 로컬 개발 스크립트는 저장소 루트 uploads를 사용하므로 소스 디렉토리 backend와 구분합니다.

공지·공모전 첨부파일은 FILE_UPLOAD_DIR 아래 `private/` 디렉토리에 저장되며 앱이 처음 저장할 때 만듭니다(unit의 `UMask=0027`로 750 권한). 같은 업로드 디렉토리 안에 있으므로 업로드 백업 대상에 그대로 포함하고 소유자는 앱 계정으로 유지합니다. 이전 첨부파일은 기존 위치에 그대로 둡니다. 첨부파일은 앱의 다운로드 API로만 제공되고 앱의 `/uploads/` 핸들러는 첨부파일에 404를 응답하므로, Nginx는 `/uploads/`를 [템플릿](../nginx/yasongmuseum.conf)처럼 앱으로 프록시해야 하며 업로드 디렉토리를 `root`/`alias`로 직접 제공하면 안 됩니다. 이 변경 이전 버전의 JAR로 되돌리면 `/uploads/` 경로로 첨부파일이 다시 제공됩니다.

서버에는 JDK 21, Python 3, OpenSSH/SFTP, util-linux(flock), coreutils가 필요합니다. Nginx와 TLS 인증서는 실제 서비스 도메인에 맞춰 준비합니다. 저장소의 Nginx 템플릿을 그대로 덮어쓰지 말고 대조합니다. 서버에서는 npm이나 Maven 빌드를 실행하지 않습니다.

기존 `.env`에 `JWT_SECRET`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`가 있어야 합니다. 최초 설정에만 [백엔드 환경변수 예시](../../backend/.env.example)를 참고하고 비밀값은 서버에서 입력합니다. 기존 키와 환경파일은 유지합니다. 기본 upstream 포트는 8080이며, `SERVER_PORT`를 변경하면 Nginx와 배포 검사 주소도 함께 조정해야 합니다. systemd 환경파일에는 `export`를 쓰지 않고 `KEY=value` 형식을 사용합니다. 값은 로그나 Git에 출력하지 않습니다.

| 변수 | 용도·설정 기준 |
| --- | --- |
| `JWT_SECRET` | 필수 서명키. 표준 Base64이고 디코딩 결과가 32바이트(256비트) 이상이어야 함. 최초 준비 시 `openssl rand -base64 64`로 생성한 값을 줄바꿈 없이 저장 |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | 실제 MySQL 접속 정보. `DB_USERNAME`·`DB_PASSWORD`는 비어 있으면 안 됨(비밀번호 없는 계정은 지원하지 않음). Flyway를 실행할 계정에는 필요한 스키마 변경 권한도 부여 |
| `SERVER_PORT` | 기본 8080. 외부 HTTP/HTTPS는 Nginx의 80/443에서 처리 |
| `FILE_UPLOAD_DIR` | 업로드의 절대 경로. 기본 구성은 `/home/yasong-art-gallery/uploads` |
| `JWT_EXPIRATION` | 밀리초 단위, 기본 `86400000` |
| `GA_PROPERTY_ID`, `GA_CREDENTIALS_PATH` | 선택적 통계 설정. 자격증명 JSON은 저장소 밖에 보관 |
| `TRUSTED_PROXIES` | 선택. `X-Forwarded-For`/`X-Forwarded-Proto`를 반영할 프록시 주소(쉼표 구분 CIDR). 생략하면 같은 서버의 Nginx(`127.0.0.0/8, ::1/128`)만 신뢰. 기본 구성에서는 설정하지 않음 |

`prod` 프로필은 시작 시 `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`이 비어 있지 않은지와 JWT 키 형식·길이를 검사하며, 조건을 충족하지 않으면 요청을 받기 전에 종료합니다. journal의 `APPLICATION FAILED TO START` 항목에 누락된 변수 이름만 표시되고 값은 출력되지 않습니다. systemd 실행 인자는 `prod` 프로필을 명시합니다. 환경파일을 수정했다면 다음 서비스 재시작부터 반영됩니다. 로딩 문제는 unit의 `EnvironmentFile` 경로·파일 소유권·읽기 권한과 journal을 확인하고, 설정값 전체를 로그에 출력하지 않습니다.

앱 계정이 releases/incoming/logs/uploads를 쓸 수 있도록 관리자 계정에서 설정합니다. 기존 업로드 파일은 삭제하거나 덮어쓰지 않습니다.

```bash
sudo install -d -o yasong-art-gallery -g yasong-art-gallery -m 750 /home/yasong-art-gallery/releases /home/yasong-art-gallery/incoming /home/yasong-art-gallery/logs /home/yasong-art-gallery/uploads
sudo chown yasong-art-gallery:yasong-art-gallery /home/yasong-art-gallery/.env
sudo chmod 600 /home/yasong-art-gallery/.env
```

`deployment/yasong-art-gallery.service`를 실제 서버 환경과 비교한 뒤 설치합니다. 새 unit은 prod와 loopback 8080을 명시하므로 Nginx를 통해 접속해야 합니다. 외부 클라이언트가 8080에 직접 접속하고 있다면 먼저 Nginx 경로로 전환해야 합니다.

```bash
sudo cp deployment/yasong-art-gallery.service /etc/systemd/system/yasong-art-gallery.service
sudo systemctl daemon-reload
sudo systemctl enable yasong-art-gallery.service
```

unit 교체는 다음 재시작부터 적용됩니다. 기존 서비스 파일과 .env는 관리자만 접근 가능한 위치에 별도로 백업해두세요. SSH 계정의 홈 및 앱 디렉토리 자체를 계정이 쓸 수 있어야 합니다. 앱 실행 계정의 셸이 nologin이면 SSH를 허용할 전용 배포 계정/권한 설계가 필요합니다.

## 2. 배포용 SSH 키와 sudo

CI용 SSH 키 쌍을 준비하고 공개키를 배포 계정의 `/home/yasong-art-gallery/.ssh/authorized_keys`에 등록합니다. 이미 등록한 배포 키가 있다면 재생성하지 않습니다. 개인키는 GitHub의 production environment secret `DEPLOY_SSH_KEY`에 저장합니다. 기존 개인 SSH 키를 재사용하지 않는 편이 좋습니다.

SSH 홈 디렉토리는 대상 사용자 또는 root 소유여야 하고 다른 사용자에게 쓰기 권한이 없어야 합니다. `.ssh`는 배포 계정 소유/700, `authorized_keys`는 배포 계정 소유/600으로 설정합니다. 개인키와 등록된 공개키가 같은 쌍인지 확인합니다.

sudo 권한은 관리자 계정에서 `sudo visudo -f /etc/sudoers.d/yasong-deploy`로 아래 세 명령에만 부여합니다. 서비스 계정으로 sudo가 실제 작동하는지 서버에서 검증하세요. 이 키는 앱 배포 권한을 가지므로 production secret에 접근할 수 있는 워크플로와 main 브랜치도 보호해야 합니다.

```sudoers
yasong-art-gallery ALL=(root) NOPASSWD: /usr/bin/systemctl restart yasong-art-gallery.service, /usr/bin/systemctl stop yasong-art-gallery.service, /usr/bin/systemctl is-active --quiet yasong-art-gallery.service
```

```bash
sudo visudo -c
sudo -l -U yasong-art-gallery
sudo -u yasong-art-gallery sudo -n /usr/bin/systemctl is-active --quiet yasong-art-gallery.service
```

위 `is-active` 검사는 실행 중이면 종료 코드 0, 중지 상태면 보통 3입니다. `not allowed`나 비밀번호 요구는 sudo 설정을 확인해야 합니다.

## 3. GitHub의 production 환경

Settings → Environments → production에 다음을 설정합니다.

| 종류 | 이름 | 내용 |
| --- | --- | --- |
| Secret | DEPLOY_SSH_KEY | 배포 전용 SSH 개인키 전체 |
| Secret | DEPLOY_KNOWN_HOSTS | 서버 호스트 키를 담은 known_hosts 행 |
| Variable | DEPLOY_HOST | 서버 IPv4 주소 또는 DNS 이름 |
| Variable | DEPLOY_USER | yasong-art-gallery |
| Variable | DEPLOY_PORT | SSH 포트, 생략하면 22 |

`DEPLOY_HOST`에는 `https://`, 포트, 경로 없이 공인 IP 또는 SSH 접속용 도메인만 넣습니다. SSH 개인키와 known_hosts는 **Secrets**, 호스트·사용자·포트는 **Variables**에 등록합니다.

호스트 키는 신뢰할 수 있는 서버 콘솔/관리 경로에서 fingerprint를 확인해 등록합니다. 출처를 검증하지 않은 ssh-keyscan 결과를 그대로 신뢰하면 중간자 공격을 막을 수 없습니다. 비표준 포트는 `[hostname]:port` 형식의 known_hosts 항목이 필요합니다.

DB 비밀번호와 JWT_SECRET은 서버의 기존 .env에만 두면 됩니다. CI 테스트에는 별개의 일회용 자격증명을 사용합니다. GitHub 환경의 배포 허용 브랜치는 main으로 제한하고 가능하면 필수 승인자를 설정합니다. 저장소 main도 PR 검사를 통과해야 병합되게 설정하세요.

## 4. 배포 버튼

Actions → Build and deploy → Run workflow → main 선택 → deploy 체크 → 실행합니다. 다른 브랜치에서는 빌드만 가능하고 운영 배포 job은 실행되지 않습니다. SSH가 클라우드 방화벽/보안 그룹에서 CI runner에 허용되어 있어야 합니다. 이를 위해 SSH를 전 세계에 무작정 개방하지 말고 조직의 VPN/runner 접근 정책을 사용하세요.

Actions에서 `deploy`가 Skipped이면 서버에는 배포되지 않았습니다. 성공 로그의 `Deployed release ...`와 실제 사이트 상태를 확인합니다.

빌드/테스트 성공 후 체크섬을 검증하고 새 JAR를 releases에 보관합니다. 기존 JAR가 일반 파일인 최초 전환에서도 새 JAR 설치 전에 실제 구버전을 백업합니다. 실행 경로를 새 릴리스에 대한 symlink로 원자적으로 바꾸고 재시작합니다. .env와 uploads는 릴리스 밖에 그대로 유지합니다.

정상 여부는 단순 프로세스 실행 상태가 아니라 새 JAR와 동일한 index.html 응답과 DB를 조회하는 공개 공지 API로 확인합니다. 120초 안에 정상화되지 않으면 이전 JAR로 복구하고 재시작합니다. 기존 상태가 중지였다면 실패 시 다시 중지합니다. 서버의 flock과 GitHub concurrency로 배포가 겹치지 않게 합니다.

단일 인스턴스 재시작 배포이므로 짧은 중단이 있습니다. Flyway로 적용된 DB 변경은 JAR 롤백으로 되돌리지 않습니다. 이전 코드와 호환되는 마이그레이션, 배포 전 DB 백업이 필요합니다. 배포 중 서버 종료/SSH 연결 단절 등의 경우까지 복구가 보장되는 것은 아니므로 서버 상태도 확인하세요.

```bash
sudo systemctl status yasong-art-gallery.service
sudo journalctl -u yasong-art-gallery.service -n 100 --no-pager
readlink -f /home/yasong-art-gallery/yasong-art-gallery.jar
```

releases와 incoming은 자동 삭제하지 않습니다. 현재 실행 버전과 복구에 필요한 버전을 보존한 상태에서 오래된 파일을 정리하세요. GitHub artifact 보관 기간은 14일입니다.

## 최초 관리자 생성

새 DB는 먼저 애플리케이션을 실행해 Flyway로 스키마를 준비합니다. 배포한 JAR와 같은 버전의 `deployment/bootstrap-admin.sh`를 서버 관리자만 수정할 수 있는 디렉토리에 전달하고, 서버 관리자 계정의 대화형 터미널에서 실행합니다.

```bash
sudo bash deployment/bootstrap-admin.sh
```

이 명령은 일회성 systemd 서비스를 앱 계정으로 실행합니다. systemd가 기존 `/home/yasong-art-gallery/.env`의 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 읽으며, 셸에서 환경파일을 실행하지 않습니다. SSH로 접속할 때는 `ssh -t`로 터미널을 할당합니다. 배포 계정의 제한된 sudo 권한을 넓히지 말고 서버 관리자가 실행하세요.

아이디·이메일·이름·비밀번호와 비밀번호 확인을 입력합니다. 아이디는 3~50자, 이름은 50자 이하이며 비밀번호는 12자 이상·UTF-8 기준 72바이트 이하입니다. 비밀번호는 화면에 표시하지 않으며 명령행 인자나 파일로 전달하지 않습니다.

초기화 모드는 웹서버와 DB 마이그레이션을 실행하지 않습니다. 필요한 DB·비밀번호 처리 구성만 로드하고, 관리자 한 명을 생성한 뒤 종료합니다. 기존 서비스는 계속 실행됩니다. 이미 ADMIN이 있거나 아이디·이메일이 중복되면 기존 계정을 변경하지 않고 실패합니다. MySQL 잠금은 생성 트랜잭션이 끝날 때까지 유지해 초기화 명령의 동시 실행을 막습니다.

`관리자 계정을 생성했습니다.` 출력과 종료 코드 0을 확인한 뒤 사이트에서 입력한 계정으로 로그인합니다. 실패하면 `.env`의 DB 설정과 스키마 준비 상태를 확인하되 비밀값을 출력하거나 공유하지 않습니다. 이 명령은 자동배포에서 호출하지 않으며, 계정 복구·비밀번호 재설정은 별도 운영 절차로 처리합니다.

## 클라이언트 주소와 프록시 헤더

로그인 시도 제한과 로그인 기록은 Tomcat이 판별한 클라이언트 주소(`request.getRemoteAddr()`)를 사용합니다. 앱은 `TRUSTED_PROXIES`에 해당하는 주소(기본값: loopback)에서 온 연결의 `X-Forwarded-For`·`X-Forwarded-Proto`·`X-Forwarded-Host`·`X-Forwarded-Port`만 반영하고, 그 밖의 연결이 보낸 전달 헤더는 무시합니다.

Nginx가 외부 연결을 직접 받는 기본 구성에서는 앱으로 프록시하는 **모든** `location`(API·SPA·fallback뿐 아니라 정적 파일·`/uploads/`·헬스 검사 포함)이 전달 헤더를 클라이언트 값에 이어 붙이지 않고 직접 덮어써야 합니다. 이 헤더를 설정하지 않은 `location`이 하나라도 있으면 클라이언트가 보낸 값이 loopback 연결을 통해 그대로 앱에 전달됩니다. Nginx는 `location`에 `proxy_set_header`가 하나라도 있으면 상위(server) 수준의 `proxy_set_header`를 상속하지 않으므로, [Nginx 템플릿](../nginx/yasongmuseum.conf)은 각 `location`에 다음 묶음 전체를 둡니다.

```nginx
proxy_set_header Host $host;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_set_header X-Forwarded-Host $host;
proxy_set_header X-Forwarded-Port $server_port;
```

기존 서버는 템플릿으로 덮어쓰지 말고, 사용 중인 사이트 설정에서 `proxy_pass`가 있는 `location`을 모두 찾아 각각에 위 묶음이 빠짐없이 있는지 대조·수정합니다. `$proxy_add_x_forwarded_for`는 남기지 않습니다. 수정 후 `sudo nginx -t`가 성공한 뒤 `sudo systemctl reload nginx`로 반영합니다. 앱은 loopback(`127.0.0.1:8080`)에서만 수신하므로 외부에서 8080으로 직접 접속할 수 없어야 합니다.

```bash
sudo nginx -T 2>/dev/null | grep -n -E "location|proxy_pass|X-Forwarded|proxy_set_header Host"
```

Nginx 앞에 CDN·로드밸런서 등 다른 프록시를 두는 경우에는 Nginx의 realip 모듈(`set_real_ip_from`에 해당 프록시 대역, `real_ip_header`)로 `$remote_addr`가 실제 클라이언트 주소가 되도록 설정합니다. 이때도 `$proxy_add_x_forwarded_for`로 되돌리지 않습니다. 앱이 Nginx가 아닌 다른 서버의 프록시를 직접 거치는 구성이라면 그 프록시 주소만 `TRUSTED_PROXIES`에 지정합니다.

## HTTPS와 인증서

기존 서버는 사용 중인 도메인·Nginx 설정·인증서를 유지합니다. 신규 서버는 DNS를 연결하고 Nginx의 HTTP 설정과 `127.0.0.1:8080` 프록시를 준비한 뒤, [Certbot 공식 안내](https://certbot.eff.org/instructions)에 따라 Nginx 플러그인을 포함해 설치합니다. HTTP 인증을 사용한다면 80번 포트가 인증기관에서 접근 가능해야 합니다. 발급 전부터 존재하지 않는 인증서 경로를 Nginx에 지정하지 않습니다.

아래 도메인은 실제 서비스 도메인으로 바꿉니다. `www`도 인증서에 포함하려면 해당 DNS를 준비하고 `-d`로 추가합니다. 발급 명령은 신규 인증서가 필요한 서버에서만 실행합니다.

```bash
sudo certbot --nginx -d your-domain.example
```

설정 변경 후에는 `sudo nginx -t`가 성공한 뒤 reload합니다. 발급 및 자동 갱신 상태는 다음과 같이 점검합니다.

```bash
sudo nginx -t
sudo certbot certificates
sudo certbot renew --dry-run
systemctl list-timers --all '*certbot*'
curl -I https://your-domain.example
```

Certbot 설치 방식에 따라 갱신 작업 이름과 실행 방식이 다르므로 기존 timer 또는 스케줄을 확인합니다. 인증서 만료·DNS·HTTP 검증 실패 시 Nginx 로그와 Certbot 로그를 확인합니다. [갱신 공식 문서](https://eff-certbot.readthedocs.io/en/stable/using.html#renewing-certificates)

## 애플리케이션 로그와 보존

앱은 Spring Boot 기본 Logback 하나만 사용하며 콘솔(표준 출력)에만 기록합니다. `logging.file.*`를 설정하지 않으므로 로그 파일을 직접 만들거나 회전하지 않고, systemd unit의 `StandardOutput=journal`/`StandardError=journal`에 따라 journald에 저장됩니다. `/home/yasong-art-gallery/logs`는 JVM heap dump 경로로만 쓰입니다. `prod` 프로필의 기본 수준은 root `WARN`, 애플리케이션 패키지 `INFO`입니다.

각 로그 줄에는 `[요청 ID]`가 붙고, 같은 값이 응답의 `X-Request-Id` 헤더로 반환됩니다. 요청에 영문·숫자·`.`·`_`·`-`로 이루어진 8~64자의 `X-Request-Id`가 있으면 그 값을 쓰고, 없거나 형식이 다르면 새로 생성합니다. 오류 문의를 받으면 브라우저 개발자 도구에서 확인한 헤더 값으로 해당 요청의 로그를 찾습니다.

```bash
sudo journalctl -u yasong-art-gallery.service --since "1 hour ago" --grep '<요청 ID>' --no-pager
```

Nginx access log와 연결하려면 앱으로 프록시하는 각 `location`에 `proxy_set_header X-Request-Id $request_id;`를 추가하고 `log_format`에 `$request_id`를 넣을 수 있습니다. 이 설정은 선택 사항이며 저장소의 Nginx 템플릿에는 포함하지 않았습니다.

기록 범위는 다음과 같습니다.

- 일반 작업 로그는 사용자·리소스의 숫자 ID, 역할, 건수 위주로 남깁니다. 아이디·이메일·클라이언트 주소·원본 파일명·텍스트 설정 값은 `INFO` 이상에 기록하지 않습니다.
- 관리자 감사 로그(권한 변경, 계정 삭제, 마지막 관리자 제거 거부)는 행위자 아이디(`actor`)와 대상 ID·역할을 기록합니다.
- 로그인 시도 제한이 시작되는 순간에만 `WARN` `Login block started` 한 줄을 남깁니다. 차단 종류(`key=ip`/`key=username`), 그 시도를 보낸 클라이언트 주소(`request.getRemoteAddr()`), 차단 시간이 포함되며 아이디는 포함하지 않습니다. 차단 중에 거부된 시도는 다시 기록하지 않습니다.
- 로그인 성공·실패의 아이디·클라이언트 주소·브라우저 정보는 애플리케이션 로그가 아니라 DB의 `login_logs` 테이블에 저장됩니다. 앱은 이 테이블을 자동으로 정리하지 않으므로 보존 기간은 운영 정책으로 정하고 DB 관리자가 정리합니다.
- 예상하지 못한 서버 오류(500)는 진단을 위해 예외 stack trace를 `ERROR`로 기록합니다. 예외 메시지에 입력값 일부가 포함될 수 있으므로 journal 열람 권한을 제한합니다.

journal은 root와 `adm`·`systemd-journal` 그룹만 읽을 수 있습니다. 앱 실행 계정과 배포 계정을 이 그룹에 추가하지 않습니다. heap dump(`logs/heapdump.hprof`)에는 메모리의 개인정보와 비밀값이 포함될 수 있고 자동 회전되지 않습니다. 같은 이름의 파일이 있으면 JVM이 새 dump를 쓰지 않으므로, 분석 후 안전하게 옮기거나 삭제합니다.

journald의 보존 용량·기간은 서버 전체 설정입니다. 기본값은 저장 위치 파일시스템 크기의 일부(최대 4G)까지 보존하며 기간 제한이 없습니다. 보존 정책을 명시하려면 서버 관리자가 drop-in을 추가합니다. 아래 값은 예시이며 디스크 여유와 운영 정책에 맞게 정합니다. 이 저장소의 배포 스크립트는 journald 설정을 변경하지 않으므로 실제 서버 적용 여부는 서버에서 확인해야 합니다.

```ini
# /etc/systemd/journald.conf.d/retention.conf
[Journal]
Storage=persistent
SystemMaxUse=1G
MaxRetentionSec=90day
```

```bash
sudo systemctl restart systemd-journald
systemd-analyze cat-config systemd/journald.conf
journalctl --disk-usage
```

## 수동 복구

현재 symlink를 확인하고, releases에서 검증된 이전 JAR를 선택하여 같은 배포 스크립트로 배포할 수 있습니다. 기존 releases의 커밋 SHA 또는 커밋SHA-runID-attempt를 release ID로 사용합니다. 자동 복구 실패, unit 변경, .env 변경은 관리자 확인이 필요하며, JAR 복구가 설정이나 DB를 되돌리지는 않습니다.
