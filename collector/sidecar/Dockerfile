# 브라우저 컨테이너 이미지 (ADR 0026 결정 8) — 차단 통과 수집 계층의 계층 2.
# 빌드 문맥은 collector/ 입니다(compose.vultr.yml: context ./collector, dockerfile sidecar/Dockerfile).
# 운영 서버의 compose 덧붙임에만 있는 서비스라 로컬·QA 스택에는 이 이미지가 없습니다.

# 브라우저 드라이버(patchright)를 돌리는 Node.js — 공식 이미지에서 실행 파일 하나만 가져옵니다. 드라이버 꾸러미가 품고 온 Node는 그 꾸러미의 새 판이
# 나올 때만 바뀌어, 그 사이에 나온 Node·OpenSSL의 보안 수정이 들어오지 않습니다. 태그가 24 계열을 따라 움직이고 서버 배포가 --pull로 받으므로
# 화면 이미지(node:24-alpine)와 같은 방식으로 올라갑니다. 데비안 이미지를 쓰는 까닭: 이 파일의 실행 이미지와 같은 glibc용 실행 파일입니다.
FROM node:24-slim AS node

FROM python:3.11-slim

# Chrome이 화면을 그릴 가상 디스플레이(Xvfb). Chrome과 그 시스템 라이브러리는 아래 patchright install이 받습니다.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates xvfb xauth \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /srv

# 의존성은 간접 의존성까지 고정돼 있습니다(sidecar/pinned.txt — CI의 pip-audit도 이 파일을 봅니다).
COPY sidecar/pinned.txt ./pinned.txt
# 드라이버는 PLAYWRIGHT_NODEJS_PATH의 Node로 뜹니다(없으면 꾸러미 안의 driver/node). 꾸러미의 것은 같은 층에서 지웁니다 — 쓰지 않는 옛 판이 남지
# 않고, 이 값이 빠지면 옛 판으로 조용히 돌아가는 대신 브라우저가 뜨지 않습니다. 꾸러미의 폴더 모양이 바뀌면 rm이 실패해 빌드에서 드러납니다.
COPY --from=node /usr/local/bin/node /usr/local/bin/node
ENV PLAYWRIGHT_NODEJS_PATH=/usr/local/bin/node
RUN pip install --no-cache-dir -r pinned.txt \
    && rm "$(python -c 'import pathlib, patchright; print(pathlib.Path(patchright.__file__).parent / "driver" / "node")')"

# Chrome 안정 채널과 의존 라이브러리 — 이 층을 만들 때의 안정판을 받습니다(보안 패치를 받으려고 판을 고정하지 않음).
# 층 캐시가 있으면 다시 받지 않습니다(--pull은 FROM 이미지만 다시 봄). 그래서 앞의 층(베이스·Node·pip)이 바뀌거나 CHROME_REFRESH 값이 바뀔 때 이 층을 새로 만듭니다 —
# 서버 배포(scripts/vultr/deploy.sh)가 ISO 주(예: 2026-W48)를 넘겨 주에 한 번 새로 받고, 값이 비면(로컬·CI) 캐시를 그대로 씁니다(QA-1004).
# ARG는 아래 RUN이 참조해야 캐시 열쇠에 들어갑니다. 급히 올릴 때: docker compose build --build-arg CHROME_REFRESH=<새 값> browser
ARG CHROME_REFRESH=
RUN echo "chrome refresh: ${CHROME_REFRESH}" \
    && patchright install --with-deps chrome \
    && rm -rf /var/lib/apt/lists/*

# 베이스 이미지에 든 패키지와 위 층들이 깐 패키지를 Debian 저장소의 수정판까지 올립니다. 층 캐시가 있으면 --pull도 다시 쓰므로, 서버 배포
# (scripts/vultr/deploy.sh)가 OS_PKG_REFRESH(ISO 주, 주간 유지보수는 그날 날짜)를 넘겨 값이 바뀔 때 새로 만듭니다(ADR 0053). Chrome 층 뒤에 두어
# 이 값만 바뀔 때는 Chrome을 다시 받지 않습니다. 값이 비면(로컬·CI) 캐시 그대로.
ARG OS_PKG_REFRESH=
RUN echo "os packages refresh: ${OS_PKG_REFRESH}" \
    && apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y --no-install-recommends \
    && rm -rf /var/lib/apt/lists/*

# root로 돌지 않습니다. 쓰는 곳은 프로필 볼륨(/profile)과 /tmp·홈뿐이고 코드는 읽기만 합니다.
RUN useradd --create-home --uid 10001 --shell /usr/sbin/nologin app \
    && mkdir -p /profile \
    && chown app:app /profile

COPY sidecar ./sidecar
RUN chmod -R a+rX /srv/sidecar

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    TZ=Asia/Seoul \
    BROWSER_PROFILE_DIR=/profile

USER app

EXPOSE 8191

# 가상 디스플레이 안에서 내부 서비스를 띄웁니다. 브라우저는 요청이 올 때만 뜨고 끝나면 닫힙니다.
CMD ["xvfb-run", "-a", "--server-args=-screen 0 1366x768x24", "uvicorn", "sidecar.app:create_app", "--factory", "--host", "0.0.0.0", "--port", "8191", "--no-access-log"]
