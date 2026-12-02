# syntax=docker/dockerfile:1
# The jar is built before the image (CI: mvn -B package -DskipTests, with the Maven cache of the runner; by hand the
# same command first): the image only runs it.
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY target/money-manage-backend-*.jar app.jar
# database: DB_URL, DB_USER, DB_PASSWORD (PostgreSQL); schema managed by Flyway
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD wget -qO- http://127.0.0.1:8080/actuator/health || exit 1
# heap: 60% of the container limit; Spring needs ~200M outside it (at 75% of 512M the kernel killed it, 02/12)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "app.jar"]
