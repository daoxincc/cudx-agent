# syntax=docker/dockerfile:1

# ==============================================================================
# Stage 1: Build cudx-retrieval-service
# Build from repository root:
#   docker build -f cudx-retrieval-service/Dockerfile -t cudx-retrieval-service:latest .
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder

WORKDIR /workspace

COPY pom.xml ./
COPY cudx-common/pom.xml ./cudx-common/
COPY cudx-common-mybatis/pom.xml ./cudx-common-mybatis/
COPY cudx-gateway/pom.xml ./cudx-gateway/
COPY cudx-platform-admin/pom.xml ./cudx-platform-admin/
COPY cudx-system-service/pom.xml ./cudx-system-service/
COPY cudx-agent-runtime/pom.xml ./cudx-agent-runtime/
COPY cudx-retrieval-service/pom.xml ./cudx-retrieval-service/
COPY cudx-audit-service/pom.xml ./cudx-audit-service/
COPY cudx-file-service/pom.xml ./cudx-file-service/

COPY cudx-common/src ./cudx-common/src
COPY cudx-common-mybatis/src ./cudx-common-mybatis/src
COPY cudx-retrieval-service/src ./cudx-retrieval-service/src

RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -pl cudx-retrieval-service -am package -DskipTests \
    && find cudx-retrieval-service/target -maxdepth 1 -name 'cudx-retrieval-service-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' -exec cp {} /workspace/app.jar \;

# ==============================================================================
# Stage 2: Runtime
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine

ENV TZ=Asia/Shanghai \
    SPRING_PROFILES_ACTIVE=prod \
    CUDX_LOGGING_DIR=/app/logs \
    RETRIEVAL_STORAGE_DIR=/app/data/uploads \
    JAVA_OPTS="-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom" \
    SKYWALKING_ENABLED=false \
    SKYWALKING_AGENT_JAR=/opt/skywalking-agent/skywalking-agent.jar \
    SW_AGENT_NAME=cudx-retrieval-service \
    SW_AGENT_COLLECTOR_BACKEND_SERVICES=cudx-skywalking-oap:11800

RUN apk add --no-cache tzdata \
    && cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime \
    && echo "Asia/Shanghai" > /etc/timezone \
    && addgroup -S cudx && adduser -S -G cudx cudx \
    && mkdir -p /app/logs /app/data/uploads \
    && chown -R cudx:cudx /app

WORKDIR /app
COPY --from=builder --chown=cudx:cudx /workspace/app.jar /app/app.jar

USER cudx
EXPOSE 8093

ENTRYPOINT ["sh", "-c", "AGENT_OPT=''; if [ \"$SKYWALKING_ENABLED\" = \"true\" ] && [ -f \"$SKYWALKING_AGENT_JAR\" ]; then AGENT_OPT=\"-javaagent:$SKYWALKING_AGENT_JAR\"; fi; exec java $AGENT_OPT $JAVA_OPTS -jar /app/app.jar"]
