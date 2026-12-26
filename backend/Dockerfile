# ==============================================================================
# Teacher-AI 后端全量容器镜像（Java 21 + Python 3 沙箱运行时 + 非 root 运行用户）
# ==============================================================================

FROM maven:3.9.11-eclipse-temurin-21 AS builder
WORKDIR /build

COPY pom.xml ./
COPY common-contract/pom.xml common-contract/
COPY block1-infra-ai/pom.xml block1-infra-ai/
COPY block2-knowledge-rag/pom.xml block2-knowledge-rag/
COPY block3-orchestration/pom.xml block3-orchestration/
COPY block4-lesson-export/pom.xml block4-lesson-export/
COPY block5-code-sandbox/pom.xml block5-code-sandbox/
COPY block6-course-lecture/pom.xml block6-course-lecture/
COPY block7-realtime-qa/pom.xml block7-realtime-qa/
COPY block8-adaptive-learning/pom.xml block8-adaptive-learning/
COPY app-bootstrap/pom.xml app-bootstrap/

RUN mvn -B -q dependency:go-offline || true

COPY . .
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy AS runtime
ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    SPRING_PROFILES_ACTIVE=docker \
    STORAGE_ROOT=/app/storage

# 安装 Block 5 Python 沙箱所需的受控 Python 3 运行时、curl 探活工具与时区数据，并建立 python -> python3 软链
RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 curl tzdata ca-certificates \
    && ln -sf /usr/bin/python3 /usr/bin/python \
    && ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone \
    && rm -rf /var/lib/apt/lists/*

# 使用非 root 专用账号运行应用与 Python 沙箱子进程
RUN groupadd --gid 10001 teacherai \
    && useradd --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin teacherai \
    && mkdir -p /app /app/storage \
    && chown -R teacherai:teacherai /app

WORKDIR /app
COPY --from=builder --chown=teacherai:teacherai /build/app-bootstrap/target/app-bootstrap-*.jar /app/app.jar

USER teacherai
EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=5s --start-period=35s --retries=12 \
  CMD curl -fsS http://127.0.0.1:8080/api/system/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-Dfile.encoding=UTF-8", "-jar", "/app/app.jar"]
