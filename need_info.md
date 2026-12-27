# 배포 체크리스트

1. MariaDB 전체 백업 (`mysqldump`)
2. DB 마이그레이션 (`users`, `user_domain`, `domain_record`, `Admins` FK 전환 / 구 테이블 DROP 금지)
3. OCI Object Storage에 정적 파일 4종 덮어쓰기 (`style.css`, `admin.css`, `script.js`, `admin.js`)
4. Redis 기존 세션 일괄 삭제 (`spring:session:*`)
5. `./gradlew bootJar` 빌드 후 웹 서버 2대(`prod`) 기동
6. 스모크 테스트 (로그인, 레코드 수정·동기화, `/admin`, `/test` 404)
7. 안정화 후 `ddl-auto=validate` 전환 및 구 테이블·레거시 클래스 정리
