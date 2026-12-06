# Tests run in the build: a red test stops the image.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
RUN useradd -r -u 10002 app
WORKDIR /app
COPY --from=build /app/target/leo-idp-connector-*.jar app.jar
USER app
ENV JAVA_TOOL_OPTIONS="-Xmx320m -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
