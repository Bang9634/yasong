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

단일 인스턴스 재시작 배포이므로 짧은 중단이 있습니다. Flyway로 적용된 DB 변경은 JAR 롤백으로 되돌리지 않습니다. 이전 코드와 호환되는 마이그레이션, 배포 전 DB 백업이 필요합니다([DB·업로드 백업과 복구](#db업로드-백업과-복구)). 배포 중 서버 종료/SSH 연결 단절 등의 경우까지 복구가 보장되는 것은 아니므로 서버 상태도 확인하세요.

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

## DB·업로드 백업과 복구

JAR 릴리스 보관(`releases/`)은 DB와 업로드 파일을 복구하지 못합니다. 저장소에는 아래 백업·복구 도구와 예시 unit이 있지만 **자동 설치·활성화되지 않습니다.** 실제 서버에 이미 있는 백업(호스팅 스냅샷, 별도 스크립트 등)의 존재와 보존 상태는 서버에서 운영자가 확인해야 하며, 이 문서는 그 결과를 대신하지 않습니다.

| 파일 | 역할 |
| --- | --- |
| [backup.sh](../backup.sh) | DB 덤프와 업로드 루트 전체 보관, 체크섬·manifest 작성, 보존 개수 정리, 선택적 암호화·외부 복사 hook |
| [restore.sh](../restore.sh) | 체크섬 검증 후 별도 DB·디렉토리로 복원하고 테이블 행 수·파일 수 출력 |
| [backup/](../backup/) | systemd service·timer·실패 알림 예시, 설정·MySQL 옵션 파일 예시 |

### 백업 동작

- **자격증명**: 스크립트는 `.env`를 읽거나 실행하지 않습니다. DB 접속 정보는 관리자가 만든 MySQL 옵션 파일(root 소유, 600)을 `--defaults-extra-file`로만 전달하므로 명령행·프로세스 목록·환경변수에 비밀번호가 나타나지 않습니다. 옵션 파일 권한이 600보다 넓거나 소유자가 root/실행 계정이 아니면 접속 전에 중단합니다. 앱 계정 대신 읽기 전용 백업 계정을 쓰면 앱 비밀번호 교체와 무관하고, 백업 경로가 유출돼도 DB 변경 권한이 없습니다. `bootstrap-admin.sh`처럼 `systemd-run`으로 unit의 `EnvironmentFile`을 읽는 방식은 JDBC URL 해석과 비밀번호 전달(`MYSQL_PWD`)이 추가로 필요해 택하지 않았습니다.
- **순서와 일관성**: `mysqldump --single-transaction`으로 InnoDB 스냅샷 하나를 먼저 덤프하고, 이어서 `FILE_UPLOAD_DIR` 루트 전체(공개 이미지뿐 아니라 하위의 비공개 첨부 디렉토리 포함)를 tar로 묶습니다. 앱은 새 파일을 먼저 저장한 뒤 DB에 참조를 기록하므로, 스냅샷이 참조하는 파일은 스냅샷 시점에 이미 존재합니다. 더 이상 참조하지 않는 파일은 커밋 뒤 `file.cleanup.delete-delay`(기본 10분)가 지나야 지워지므로, 덤프 시작부터 보관 완료까지가 이 지연보다 짧으면 스냅샷이 참조하는 파일은 보관본에 포함됩니다. 앱의 정리 작업은 시간과 관계없이 실행되므로, 탐색 목록에 있던 파일이 보관 직전에 지워지면 그 파일만 건너뛰고 경고와 manifest의 `upload_files_vanished`로 남깁니다(어차피 삭제 대상인 파일 하나 때문에 그날 백업 전체를 잃지 않기 위함). 권한 부족 등 그 밖의 읽기 오류는 백업을 실패시킵니다. `upload_files`는 tar가 실제로 보관한 일반 파일 수이므로 보관본과 항상 일치합니다. 소요 시간은 manifest의 `consistency_window_seconds`에 기록하고 `BACKUP_MAX_WINDOW_SECONDS`(기본 540초)를 넘으면 경고합니다. 이 판단은 삭제가 지연 삭제 큐를 거친다는 현재 코드 기준이며, 덤프 뒤 생성된 파일은 DB 참조 없이 보관본에 들어갈 수 있습니다(복원 후 고아 파일 보고서로 확인 가능). 서비스를 멈추지 않으므로 완전한 동시점은 아닙니다. 완전한 동시점이 필요하면 짧은 중단을 감수하고 서비스를 멈춘 상태에서 백업합니다.
- **출력**: `BACKUP_ROOT/<UTC 시각>/`에 `database.sql.gz`, `uploads.tar.gz`, `manifest.txt`(DB 이름·문자셋·Flyway 버전, 업로드 경로·파일 수, 실행 중인 release ID와 JAR SHA-256, 암호화 여부), `SHA256SUMS`를 만듭니다. 디렉토리는 700, 파일은 600입니다. 작업은 `.incomplete-*`에서 진행하고 검증이 끝난 뒤 이름을 바꾸므로, 실패한 실행은 완료 백업으로 남지 않습니다. `BACKUP_ROOT`가 업로드 디렉토리 안에 있거나 group/other 권한이 있으면 거부합니다.
- **보존**: 성공한 경우에만 최신 `BACKUP_KEEP`개(기본 14)를 남기고 오래된 완료 백업을 지웁니다. 하루 한 번 실행하면 14일치입니다. 이름 형식이 다른 디렉토리는 건드리지 않습니다.
- **암호화(선택, 기본 비활성)**: `BACKUP_AGE_RECIPIENTS_FILE`에 [age](https://age-encryption.org/) 공개키 파일을 지정하면 덤프와 보관본을 평문 파일 없이 바로 암호화(`.age`)합니다. 개인키는 서버에 두지 않고 오프라인으로 보관합니다.
- **외부 복사(선택, 기본 비활성)**: `BACKUP_OFFSITE_HOOK`에 실행 파일을 지정하면 로컬 백업 완료 후 `<hook> <백업 디렉토리>`로 호출합니다. 업로드 대상·자격증명은 hook과 그 설정 파일이 담당하고 저장소에는 넣지 않습니다.
- **종료 코드**: 0 성공, 1 실패(새 백업을 남기지 않고 정리도 하지 않음), 2 사용법 오류, 3 로컬 백업은 성공했지만 외부 복사 hook 실패. 0이 아니면 systemd의 `OnFailure=`가 실행됩니다.
- `flock`으로 백업끼리, 그리고 복원 중인 백업이 정리되지 않도록 복원과도 겹치지 않게 합니다.

### 설치 (관리자, 최초 1회)

1. 배포한 버전과 같은 스크립트를 root만 수정할 수 있는 위치에 설치합니다.

   ```bash
   sudo install -d -m 755 /usr/local/lib/yasong-art-gallery /etc/yasong-art-gallery
   sudo install -m 755 deployment/backup.sh deployment/restore.sh /usr/local/lib/yasong-art-gallery/
   ```

2. MySQL에 백업 전용 계정을 만듭니다. 비밀번호는 서버에서 생성해 옵션 파일에만 저장하고, 계정 host는 실제 접속 방식(socket/TCP)에 맞춥니다. 현재 스키마에는 저장 프로시저·트리거가 없어 아래 권한으로 충분합니다(디스포저블 MySQL 8.4에서 확인). 이후 저장 프로시저를 추가하면 `SHOW_ROUTINE` 권한도 필요합니다.

   ```sql
   CREATE USER 'yasong_backup'@'localhost' IDENTIFIED BY '<서버에서 생성한 값>';
   GRANT SELECT, SHOW VIEW, TRIGGER, LOCK TABLES ON `<운영 DB 이름>`.* TO 'yasong_backup'@'localhost';
   ```

3. 옵션 파일과 설정 파일을 root 전용으로 만들고 [예시](../backup/mysql-option-file.example)·[설정 예시](../backup/backup.env.example)를 참고해 서버에서 값을 입력합니다. `BACKUP_DB_NAME`과 `BACKUP_UPLOAD_DIR`은 `.env`의 `DB_URL`·`FILE_UPLOAD_DIR`과 일치해야 합니다(스크립트는 `.env`를 읽지 않습니다).

   ```bash
   sudo install -m 600 -o root -g root /dev/null /etc/yasong-art-gallery/backup-mysql.cnf
   sudo install -m 600 -o root -g root /dev/null /etc/yasong-art-gallery/backup.env
   sudoedit /etc/yasong-art-gallery/backup-mysql.cnf
   sudoedit /etc/yasong-art-gallery/backup.env
   sudo install -d -m 700 /var/backups/yasong-art-gallery
   ```

4. 예시 unit을 검토한 뒤 설치하고, 먼저 한 번 수동으로 실행해 결과를 확인합니다. 그 다음에 timer를 켭니다.

   ```bash
   sudo cp deployment/backup/yasong-art-gallery-backup.service deployment/backup/yasong-art-gallery-backup.timer \
       'deployment/backup/yasong-art-gallery-backup-failure@.service' /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemctl start yasong-art-gallery-backup.service
   sudo journalctl -u yasong-art-gallery-backup.service -n 50 --no-pager
   sudo systemctl enable --now yasong-art-gallery-backup.timer
   systemctl list-timers 'yasong-art-gallery-backup*'
   ```

   마이그레이션이 포함된 배포 전에는 `sudo systemctl start yasong-art-gallery-backup.service`로 별도 백업을 만듭니다. 백업 디렉토리가 같은 디스크에 있으면 디스크·서버 손실에는 대비할 수 없으므로 외부 보관을 함께 구성해야 합니다.

### 실패 알림

service의 `OnFailure=`가 [실패 hook 예시](../backup/yasong-art-gallery-backup-failure@.service)를 실행합니다. 기본값은 journal에 오류 등급 기록만 남기므로, 운영자가 실제로 확인하는 채널(로컬 MTA 메일, 비밀 URL을 root 전용 파일에서 읽는 웹훅 스크립트 등)로 바꿔야 알림이 됩니다. 알림에 백업 내용이나 자격증명을 넣지 않습니다. timer가 아예 실행되지 않는 경우는 `OnFailure=`로 잡히지 않으므로, 가장 최근 완료 백업이 26시간보다 오래됐는지 확인하는 별도 점검(모니터링 또는 주간 수동 점검)을 권장합니다.

```bash
sudo find /var/backups/yasong-art-gallery -mindepth 1 -maxdepth 1 -type d -name '2*Z' -mmin -1560 | sort | tail -1
```

출력이 없으면 최근 26시간 안에 완료된 백업이 없는 것입니다.

### 복구 리허설

복원 시험은 운영 DB가 아닌 별도 DB(가능하면 별도 MySQL 인스턴스)와 별도 디렉토리에서 진행합니다. `restore.sh`는 먼저 `SHA256SUMS`를 검증하고, 기본값으로 `<원본 DB>_restore` DB와 `/var/tmp/yasong-restore/<백업 이름>/uploads`에 복원합니다. manifest의 운영 DB 이름·업로드 경로, `LIVE_DB_NAME`, `LIVE_UPLOAD_DIR`(기본 `/home/yasong-art-gallery/uploads`)과 같거나 겹치는 대상은 `--i-understand-live-target` 없이 거부합니다. 어떤 경우에도 테이블이 있는 DB나 비어 있지 않은 디렉토리에는 복원하지 않습니다. 복원 계정은 백업 계정과 분리하고 리허설 DB에만 권한을 줍니다.

```sql
CREATE USER 'yasong_restore'@'localhost' IDENTIFIED BY '<서버에서 생성한 값>';
GRANT ALL PRIVILEGES ON `<운영 DB 이름>_restore`.* TO 'yasong_restore'@'localhost';
```

```bash
sudo install -m 600 -o root -g root /dev/null /etc/yasong-art-gallery/restore-mysql.cnf
sudoedit /etc/yasong-art-gallery/restore-mysql.cnf
sudo ls /var/backups/yasong-art-gallery
sudo /usr/local/lib/yasong-art-gallery/restore.sh /var/backups/yasong-art-gallery/<백업 이름>
# 암호화한 백업: 오프라인 개인키를 임시로 가져와 지정하고 끝나면 지웁니다.
sudo RESTORE_AGE_IDENTITY_FILE=/root/<개인키 파일> /usr/local/lib/yasong-art-gallery/restore.sh /var/backups/yasong-art-gallery/<백업 이름>
```

출력의 원본 DB 이름, 테이블별 행 수, Flyway 버전, 업로드 파일 수(manifest와 불일치하면 실패)를 기록하고 운영 DB의 같은 테이블 행 수와 비교합니다(운영 DB는 백업 이후 바뀌었을 수 있습니다). 가능하면 manifest의 release ID와 같은 JAR를 다른 포트로 띄워 복원 DB(`DB_URL`)와 복원 디렉토리(`FILE_UPLOAD_DIR`)로 화면·첨부를 확인합니다. 리허설 DB와 디렉토리에도 개인정보가 있으므로 확인 후 `DROP DATABASE`와 디렉토리 삭제로 정리합니다. 실행 날짜·백업 이름·소요 시간·결과만 비공개 운영 기록에 남깁니다.

### 실제 장애 복구 절차

1. 원인을 확인하고 서비스를 멈춥니다: `sudo systemctl stop yasong-art-gallery.service`.
2. 손상됐더라도 현재 상태를 먼저 백업합니다(`sudo systemctl start yasong-art-gallery-backup.service`). 되돌릴 근거와 조사 자료가 됩니다.
3. 복구 시점의 백업을 고르고 새 이름으로 복원합니다. 업로드는 같은 파일시스템의 형제 디렉토리로 복원하면 이후 교체가 이름 변경만으로 끝납니다. 복원 계정(`restore-mysql.cnf`)은 리허설 DB에만 권한이 있으므로, 복원 전에 새 대상 DB 권한을 줍니다. 복원 옵션 파일이 운영 MySQL 서버를 가리켜야 합니다(리허설용으로 별도 인스턴스를 가리키고 있다면 운영 서버용 복구 옵션 파일을 따로 만들어 `RESTORE_MYSQL_DEFAULTS_FILE`로 지정합니다).

   ```sql
   GRANT ALL PRIVILEGES ON `<운영 DB 이름>_restored_<날짜>`.* TO 'yasong_restore'@'localhost';
   ```

   ```bash
   sudo /usr/local/lib/yasong-art-gallery/restore.sh \
       --target-db <운영 DB 이름>_restored_<날짜> \
       --target-upload-dir /home/yasong-art-gallery/uploads.restored-<날짜> \
       /var/backups/yasong-art-gallery/<백업 이름>
   # 운영 서버용 복구 옵션 파일을 따로 쓰는 경우
   sudo RESTORE_MYSQL_DEFAULTS_FILE=/etc/yasong-art-gallery/recovery-mysql.cnf /usr/local/lib/yasong-art-gallery/restore.sh ...
   ```

   복원과 검증이 끝나면 복원 계정의 권한을 회수합니다. 새 DB가 운영 DB가 되므로 복원 계정이 계속 쓰기 권한을 갖지 않게 합니다.

   ```sql
   REVOKE ALL PRIVILEGES ON `<운영 DB 이름>_restored_<날짜>`.* FROM 'yasong_restore'@'localhost';
   ```

4. 검증 출력을 확인한 뒤 전환합니다. 앱 DB 계정에 새 DB 권한을 주고 `.env`의 `DB_URL` DB 이름을 새 DB로 바꿉니다(MySQL은 DB 이름 변경을 지원하지 않으므로 기존 DB를 덮지 않고 전환하는 방식을 기본으로 합니다). 업로드는 기존 디렉토리를 옆으로 옮기고 복원본을 제자리로 옮깁니다.

   ```bash
   sudo mv /home/yasong-art-gallery/uploads /home/yasong-art-gallery/uploads.before-restore-<날짜>
   sudo mv /home/yasong-art-gallery/uploads.restored-<날짜> /home/yasong-art-gallery/uploads
   sudo chown -R yasong-art-gallery:yasong-art-gallery /home/yasong-art-gallery/uploads
   ```

   기존 DB 이름을 그대로 써야 한다면 기존 DB를 비운 뒤 `--i-understand-live-target`으로 복원합니다. 이 경우에도 대상은 비어 있어야 합니다.
5. 백업의 Flyway 버전이 현재 JAR보다 낮으면 시작 시 이후 마이그레이션이 적용됩니다. 백업이 현재 JAR보다 새 스키마라면 manifest의 release ID에 해당하는 JAR로 [수동 복구](#수동-복구)합니다.
6. 서비스를 시작하고 화면·로그인·첨부를 확인합니다. 이전 DB와 `uploads.before-restore-*`는 정상 운영을 확인할 때까지 보존하고, 이후 보존 정책에 따라 정리합니다.
7. **DB 이름을 바꿔 전환했다면 백업 대상도 함께 바꿉니다.** 바꾸지 않으면 이후 정기 백업이 성공으로 끝나도 복구 이후의 데이터가 아니라 이전 DB를 계속 담습니다.
   - 백업 계정에 새 DB 권한을 주고, 이전 DB를 정리할 때 이전 권한을 회수합니다.

     ```sql
     GRANT SELECT, SHOW VIEW, TRIGGER, LOCK TABLES ON `<새 DB 이름>`.* TO 'yasong_backup'@'localhost';
     REVOKE SELECT, SHOW VIEW, TRIGGER, LOCK TABLES ON `<이전 DB 이름>`.* FROM 'yasong_backup'@'localhost';
     ```

   - `sudoedit /etc/yasong-art-gallery/backup.env`로 `BACKUP_DB_NAME`을 `.env`의 `DB_URL`과 같은 새 DB 이름으로 바꿉니다. 업로드 경로를 바꿨다면 `BACKUP_UPLOAD_DIR`도 맞춥니다. 리허설용 `restore-mysql.cnf` 계정 권한과 `LIVE_DB_NAME` 사용 여부도 새 이름 기준으로 점검합니다.
   - 수동 백업을 한 번 실행하고 새 백업의 `manifest.txt`에서 `db_name`이 새 DB 이름인지, `flyway_version`이 새 DB의 버전과 같은지 확인합니다. 가능하면 그 백업을 리허설 대상으로 복원해 행 수가 새 DB와 맞는지 봅니다.

     ```bash
     sudo systemctl start yasong-art-gallery-backup.service
     sudo journalctl -u yasong-art-gallery-backup.service -n 20 --no-pager
     sudo sh -c 'grep -E "^(db_name|flyway_version|upload_dir|upload_files)=" "$(ls -d /var/backups/yasong-art-gallery/2*Z | tail -1)/manifest.txt"'
     ```

### 백업 정책 제안 (운영자 결정 필요)

아래는 현재 규모(단일 서버·단일 MySQL)를 가정한 **제안**이며 확정된 운영 정책이 아닙니다. 목표치·보관 위치·키 관리 책임자는 운영자가 결정하고, 결정 내용은 비공개 운영 기록에 남깁니다.

| 항목 | 제안 | 결정 필요 사항 |
| --- | --- | --- |
| RPO(허용 데이터 손실) | 24시간: 매일 1회 timer + 마이그레이션 배포 전 수동 백업 | 더 짧아야 하면 실행 빈도 증가 또는 binlog 기반 시점 복구(이 도구 범위 밖) |
| RTO(복구 목표 시간) | 4시간 이내: 리허설에서 측정한 복원 시간 + 전환·확인 시간 | 리허설 결과로 확정 |
| 로컬 보존 | 최근 14개(`BACKUP_KEEP=14`) | 디스크 용량과 개인정보 보유 기간 |
| 외부 보관 | 서버와 다른 계정·위치(다른 클라우드 계정의 객체 저장소, 버전 관리/삭제 보호 설정)에 일 단위 복사, 주간 4개·월간 6개 보존 | 보관 서비스, 접근 계정, 비용 |
| 암호화 | 외부로 나가는 백업은 반드시 age 공개키로 암호화. 개인키는 서버 밖 2곳 이상에 오프라인 보관 | 키 보관자, 분실·교체 절차 |
| 알림 | `OnFailure=`를 실제 채널에 연결 + 최근 백업 26시간 경과 점검 | 알림 수신자 |
| 복구 리허설 | 분기 1회 이상, 스키마 변경이 큰 배포 후 1회 | 담당자, 기록 위치 |
| 접근 통제 | 백업 디렉토리·옵션 파일·외부 저장소는 관리자만 접근 | 접근 가능 인원 |

백업에는 사용자 계정(이메일·비밀번호 해시), 로그인 기록(IP), 비공개 첨부 등 개인정보가 포함됩니다. 공개 Issue·PR·채팅에 백업 파일, 경로별 실제 값, 자격증명을 첨부하지 않습니다. 체크섬은 손상 확인용이며 같은 위치에 있으므로 의도적 변조를 막지 못합니다. 외부 보관본의 변조·삭제 방지는 저장소의 삭제 보호·버전 관리 기능으로 보완합니다.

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
