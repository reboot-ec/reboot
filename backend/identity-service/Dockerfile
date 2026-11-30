# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-17-alpine AS build

WORKDIR /workspace

COPY backend/identity-service/pom.xml backend/identity-service/pom.xml
COPY backend/identity-service/src/main/ backend/identity-service/src/main/

COPY scripts/maven-package.sh scripts/maven-package.sh
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh backend/identity-service/pom.xml

FROM eclipse-temurin:17-jre-alpine

RUN addgroup -S appgroup \
    && adduser -S -G appgroup -h /app appuser \
    && chown appuser:appgroup "$JAVA_HOME/lib/security/cacerts"

WORKDIR /app

COPY --from=build --chown=appuser:appgroup \
    /workspace/backend/identity-service/target/identity-service-1.0.0-SNAPSHOT.jar \
    /app/app.jar
COPY --chown=appuser:appgroup backend/identity-service/entrypoint.sh /app/entrypoint.sh

RUN sed -i 's/\r$//' /app/entrypoint.sh \
    && chmod 0555 /app/entrypoint.sh

USER appuser

EXPOSE 8081

ENTRYPOINT ["/app/entrypoint.sh"]
