# Build context: repository root.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY protocol protocol
COPY hulotask-job-spring-boot-starter hulotask-job-spring-boot-starter
COPY plugin-api/pom.xml plugin-api/
COPY backend/pom.xml backend/
COPY plugins/sqlserver-agent-plugin/pom.xml plugins/sqlserver-agent-plugin/
COPY plugins/file-transfer-plugin/pom.xml plugins/file-transfer-plugin/
COPY examples/billing-app examples/billing-app
RUN mvn -B -pl examples/billing-app -am package -DskipTests

FROM eclipse-temurin:21-jre-jammy
RUN useradd --create-home --uid 10001 app
WORKDIR /app
COPY --from=build /build/examples/billing-app/target/billing-app-0.3.0.jar app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "app.jar"]
