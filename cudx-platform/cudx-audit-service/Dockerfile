# syntax=docker/dockerfile:1

# ==============================================================================
# Stage 1: Build cudx-audit-service
# Build from repository root:
#   docker build -f cudx-platform/cudx-audit-service/Dockerfile -t cudx-audit-service:latest .
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder

WORKDIR /workspace

COPY pom.xml ./
COPY cudx-framework/pom.xml ./cudx-framework/
COPY cudx-framework/cudx-common/pom.xml ./cudx-framework/cudx-common/
COPY cudx-framework/cudx-mybatis-spring-boot-starter/pom.xml ./cudx-framework/cudx-mybatis-spring-boot-starter/
COPY cudx-framework/cudx-export-spring-boot-starter/pom.xml ./cudx-framework/cudx-export-spring-boot-starter/
COPY cudx-gateway/pom.xml ./cudx-gateway/
COPY cudx-platform/pom.xml ./cudx-platform/
COPY cudx-platform/cudx-auth-service/pom.xml ./cudx-platform/cudx-auth-service/
COPY cudx-platform/cudx-system-service/pom.xml ./cudx-platform/cudx-system-service/
COPY cudx-platform/cudx-file-service/pom.xml ./cudx-platform/cudx-file-service/
COPY cudx-platform/cudx-audit-service/pom.xml ./cudx-platform/cudx-audit-service/
COPY cudx-ai/pom.xml ./cudx-ai/
COPY cudx-ai/cudx-platform-admin/pom.xml ./cudx-ai/cudx-platform-admin/
COPY cudx-ai/cudx-agent-runtime/pom.xml ./cudx-ai/cudx-agent-runtime/
COPY cudx-ai/cudx-retrieval-service/pom.xml ./cudx-ai/cudx-retrieval-service/
COPY cudx-biz/pom.xml ./cudx-biz/

COPY cudx-framework/cudx-common/src ./cudx-framework/cudx-common/src
COPY cudx-framework/cudx-mybatis-spring-boot-starter/src ./cudx-framework/cudx-mybatis-spring-boot-starter/src
COPY cudx-framework/cudx-export-spring-boot-starter/src ./cudx-framework/cudx-export-spring-boot-starter/src
COPY cudx-platform/cudx-audit-service/src ./cudx-platform/cudx-audit-service/src

RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -pl :cudx-audit-service -am package -DskipTests \
    && find cudx-platform/cudx-audit-service/target -maxdepth 1 -name 'cudx-audit-service-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' -exec cp {} /workspace/app.jar \;

# ==============================================================================
# Stage 2: Runtime
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine

ENV TZ=Asia/Shanghai \
    SPRING_PROFILES_ACTIVE=prod \
    CUDX_LOGGING_DIR=/app/logs \
    AUDIT_ARCHIVE_DIR=/app/data/audit-archives \
    JAVA_OPTS="-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SKYWALKING_ENABLED=false \
    SKYWALKING_AGENT_JAR=/opt/skywalking-agent/skywalking-agent.jar \
    SW_AGENT_NAME=cudx-audit-service \
    SW_AGENT_COLLECTOR_BACKEND_SERVICES=cudx-skywalking-oap:11800

RUN apk add --no-cache tzdata \
    && cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime \
    && echo "Asia/Shanghai" > /etc/timezone \
    && addgroup -S cudx && adduser -S -G cudx cudx \
    && mkdir -p /app/logs /app/data/audit-archives \
    && chown -R cudx:cudx /app

WORKDIR /app
COPY --from=builder --chown=cudx:cudx /workspace/app.jar /app/app.jar

USER cudx
EXPOSE 8096

ENTRYPOINT ["sh", "-c", "AGENT_OPT=''; if [ \"$SKYWALKING_ENABLED\" = \"true\" ] && [ -f \"$SKYWALKING_AGENT_JAR\" ]; then AGENT_OPT=\"-javaagent:$SKYWALKING_AGENT_JAR\"; fi; exec java $AGENT_OPT $JAVA_OPTS -jar /app/app.jar"]
