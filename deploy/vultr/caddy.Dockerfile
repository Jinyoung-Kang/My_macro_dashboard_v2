# 앞단 caddy 이미지 — 공식 이미지 위에 OS 패키지를 올리는 층 하나만 얹습니다(ADR 0053 기록 2026-12-16).
# 공식 이미지(caddy:2-alpine)는 새 caddy 판이 나올 때만 다시 만들어져, 그 사이 alpine 저장소에 나온 수정판이 들어오지 않습니다
# (2026-12 — 11-05에 만든 판에 OpenSSL 3.5.9가 여섯 주째 남음, 보안 공지 72340). 다른 이미지처럼 이 층에서 그 판까지 올립니다.
# caddy 실행 파일과 그 파일 권한(cap_net_bind_service)은 공식 이미지의 것 그대로입니다 — 설정은 compose가 Caddyfile 하나를 읽기 전용으로 붙입니다.
FROM caddy:2-alpine

# 베이스 digest와 아래 줄이 같으면 build --pull도 캐시된 층을 다시 씁니다. 서버 배포(scripts/vultr/deploy.sh)가 OS_PKG_REFRESH
# (ISO 주, 주간 유지보수는 그날 날짜)를 넘겨 값이 바뀔 때 이 층을 새로 만듭니다. ARG는 아래 RUN이 참조해야 캐시 열쇠에 들어갑니다.
ARG OS_PKG_REFRESH=
RUN echo "os packages refresh: ${OS_PKG_REFRESH}" \
    && apk upgrade --no-cache
