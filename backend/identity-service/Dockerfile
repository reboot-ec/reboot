# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-17-alpine AS build

WORKDIR /workspace

COPY pom.xml pom.xml
COPY backend/identity-service/pom.xml backend/identity-service/pom.xml
COPY scripts/maven-package.sh scripts/maven-package.sh
# Resolve the compile classpath before source changes invalidate packaging.
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh backend/identity-service/pom.xml compile
COPY backend/identity-service/src/main/ backend/identity-service/src/main/
RUN --mount=type=cache,id=reboot-maven,target=/root/.m2/repository,sharing=locked \
    sh scripts/maven-package.sh backend/identity-service/pom.xml

FROM eclipse-temurin:17-jre-alpine

ARG IDENTITY_OIDC_ENABLED=false
ARG IDENTITY_OIDC_ISSUER=
ARG IDENTITY_OIDC_JWK_SET_URI=
ARG IDENTITY_OIDC_PUBLIC_KEY=
ENV IDENTITY_OIDC_ENABLED=${IDENTITY_OIDC_ENABLED} \
    IDENTITY_OIDC_ISSUER=${IDENTITY_OIDC_ISSUER} \
    IDENTITY_OIDC_JWK_SET_URI=${IDENTITY_OIDC_JWK_SET_URI} \
    IDENTITY_OIDC_PUBLIC_KEY=${IDENTITY_OIDC_PUBLIC_KEY}

RUN addgroup -S appgroup \
    && adduser -S -G appgroup -h /app appuser

WORKDIR /app

COPY --from=build --chown=appuser:appgroup \
    /workspace/backend/identity-service/target/identity-service-1.0.0-SNAPSHOT.jar \
    /app/app.jar
USER appuser

EXPOSE 8081

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
