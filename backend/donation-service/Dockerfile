# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-17-alpine AS build

WORKDIR /workspace

COPY pom.xml pom.xml
RUN --mount=type=bind,source=.,target=/reactor \
    set -eu; for pom in /reactor/backend/*/pom.xml /reactor/shared/*/pom.xml; do \
      dest=${pom#/reactor/}; mkdir -p "${dest%/*}"; cp "$pom" "$dest"; \
    done
COPY scripts/maven-package.sh scripts/maven-package.sh
# Resolve the compile classpath before source changes invalidate packaging.
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh --reactor backend/donation-service compile
COPY shared/reboot-common-security/src/main/ shared/reboot-common-security/src/main/
COPY shared/reboot-common-web/src/main/ shared/reboot-common-web/src/main/
COPY shared/reboot-common-events/src/main/ shared/reboot-common-events/src/main/
COPY backend/donation-service/src/main/ backend/donation-service/src/main/
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh --reactor backend/donation-service

FROM eclipse-temurin:17-jre-alpine

RUN addgroup -S appgroup \
    && adduser -S -G appgroup -h /app appuser \
    && mkdir -m 0755 /app/rds

WORKDIR /app

# Public Amazon RDS trust anchors used by pgJDBC in verify-full mode.
ADD --chmod=0444 https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem /app/rds/global-bundle.pem
COPY --from=build --chown=appuser:appgroup \
    /workspace/backend/donation-service/target/donation-service-1.0.0-SNAPSHOT.jar /app/app.jar

USER appuser

EXPOSE 8086

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
