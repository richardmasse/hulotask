# Build context: repository root (multi-module Maven build).
# The jar does not depend on the processor: it is built once, on the build machine's own platform.
FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY protocol/pom.xml protocol/
COPY plugin-api/pom.xml plugin-api/
COPY hulotask-job-spring-boot-starter/pom.xml hulotask-job-spring-boot-starter/
COPY backend/pom.xml backend/
COPY examples/billing-app/pom.xml examples/billing-app/
COPY plugins/sqlserver-agent-plugin/pom.xml plugins/sqlserver-agent-plugin/
COPY plugins/file-transfer-plugin/pom.xml plugins/file-transfer-plugin/
RUN mvn -B -q -pl backend -am dependency:go-offline -DexcludeArtifactIds=hulotask-protocol,hulotask-plugin-api,hulotask-job-spring-boot-starter || true
COPY protocol/src protocol/src
COPY plugin-api/src plugin-api/src
COPY hulotask-job-spring-boot-starter/src hulotask-job-spring-boot-starter/src
COPY backend/src backend/src
RUN mvn -B -pl backend -am package -DskipTests

FROM eclipse-temurin:21-jre-jammy
# Tools available to shell tasks. Add yours here (the container's file system is read-only at run time).
RUN apt-get update && apt-get install -y --no-install-recommends openssh-client curl && rm -rf /var/lib/apt/lists/*
RUN useradd --create-home --uid 10001 hulotask
WORKDIR /app
COPY --from=build /build/backend/target/hulotask-*.jar app.jar
RUN mkdir plugins
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseZGC", "-jar", "app.jar"]
