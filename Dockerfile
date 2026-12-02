# syntax=docker/dockerfile:1
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
# Maven Central sometimes fails a download from the CI runners ("Could not transfer artifact"): each Maven step is
# tried up to three times. go-offline does not fetch the annotation processors (mapstruct-processor): the package step
# downloads them, so it gets the same retries.
RUN for i in 1 2 3; do mvn -q -B dependency:go-offline && exit 0; echo "go-offline failed, try $i"; sleep 20; done; exit 1
COPY src src
RUN for i in 1 2 3; do mvn -q -B package -DskipTests && exit 0; echo "package failed, try $i"; sleep 20; done; exit 1

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build /src/target/money-manage-backend-*.jar app.jar
# database: DB_URL, DB_USER, DB_PASSWORD (PostgreSQL); schema managed by Flyway
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD wget -qO- http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
