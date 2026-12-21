# ---- build ---------------------------------------------------------------------------------------
FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /app

# Dependencies first: this layer is reused as long as pom.xml does not change.
COPY pom.xml .
RUN mvn -q -B dependency:go-offline || true

COPY src ./src
# Tests need Docker (Testcontainers) and run in CI / locally with `./mvnw test`, not in the image build.
RUN mvn -q -B package -DskipTests

# ---- run -----------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Cross-site frontend (e.g. Firebase *.web.app → Render *.onrender.com) needs SameSite=None + Secure cookies.
# With a custom domain for both (app.example.com + api.example.com) you can switch to "lax".
ENV SESSION_COOKIE_SAME_SITE=none \
    SESSION_COOKIE_SECURE=true \
    PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring

COPY --from=build /app/target/EasyApply-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD wget -qO- "http://127.0.0.1:${PORT}/actuator/health/liveness" > /dev/null || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
