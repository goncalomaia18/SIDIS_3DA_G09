# Stage 1: build (JDK + Maven, descartados no fim)
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app

# Dependências primeiro para reutilizar cache de layers
COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src ./src
RUN mvn -B package -DskipTests \
    && cp "$(ls /app/target/*.jar | grep -v 'original' | head -n 1)" /app/app.jar

# Stage 2: runtime mínimo (JRE-only, utilizador não-root)
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app \
    && mkdir -p /app/uploads \
    && chown -R app:app /app

WORKDIR /app
COPY --from=build --chown=app:app /app/app.jar /app/app.jar

USER app
EXPOSE 8081 8443 9081

HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=6 \
  CMD wget -qO- http://127.0.0.1:9081/actuator/health/readiness | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-Djava.io.tmpdir=/tmp", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]