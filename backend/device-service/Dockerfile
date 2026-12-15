# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-17-alpine AS build

WORKDIR /workspace

COPY pom.xml pom.xml
COPY backend/device-service/pom.xml backend/device-service/pom.xml
COPY scripts/maven-package.sh scripts/maven-package.sh
# Resolve the compile classpath before source changes invalidate packaging.
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh backend/device-service/pom.xml compile
COPY backend/device-service/src/main/ backend/device-service/src/main/
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh backend/device-service/pom.xml

FROM eclipse-temurin:17-jre-alpine

RUN addgroup -S appgroup \
    && adduser -S -G appgroup -h /app appuser \
    && mkdir -m 0755 /app/rds

WORKDIR /app

# Public Amazon RDS trust anchors used by pgJDBC in verify-full mode.
ADD --chmod=0444 https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem /app/rds/global-bundle.pem
COPY --from=build --chown=appuser:appgroup \
    /workspace/backend/device-service/target/device-service-1.0.0-SNAPSHOT.jar /app/app.jar

USER appuser

EXPOSE 8083

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
