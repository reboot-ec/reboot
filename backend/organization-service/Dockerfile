# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-17-alpine AS build

WORKDIR /workspace

COPY pom.xml pom.xml
COPY backend/identity-service/pom.xml backend/identity-service/pom.xml
COPY backend/organization-service/pom.xml backend/organization-service/pom.xml
COPY backend/device-service/pom.xml backend/device-service/pom.xml
COPY backend/publication-service/pom.xml backend/publication-service/pom.xml
COPY shared/reboot-common-security/pom.xml shared/reboot-common-security/pom.xml
COPY shared/reboot-common-web/pom.xml shared/reboot-common-web/pom.xml
COPY shared/reboot-common-events/pom.xml shared/reboot-common-events/pom.xml
COPY scripts/maven-package.sh scripts/maven-package.sh
# Resolve the compile classpath before source changes invalidate packaging.
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh --reactor backend/organization-service compile
COPY shared/reboot-common-security/src/main/ shared/reboot-common-security/src/main/
COPY backend/organization-service/src/main/ backend/organization-service/src/main/
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh --reactor backend/organization-service

FROM eclipse-temurin:17-jre-alpine

RUN addgroup -S appgroup \
    && adduser -S -G appgroup -h /app appuser \
    && chown appuser:appgroup "$JAVA_HOME/lib/security/cacerts"

WORKDIR /app

COPY --from=build --chown=appuser:appgroup \
    /workspace/backend/organization-service/target/organization-service-1.0.0-SNAPSHOT.jar \
    /app/app.jar

USER appuser

EXPOSE 8082

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
