# ============================================================================
# FinLedger Engine - Multi-stage Dockerfile (Production Ready)
# Stage 1: Build
# Stage 2: Runtime (JRE only, smaller image)
# ============================================================================

# ---- Build Stage ----
FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /build

# Cache dependencies first (better layer caching)
COPY pom.xml .
RUN mvn dependency:go-offline -B -q

# Copy source and build
COPY src ./src
RUN mvn clean package -DskipTests -B -q

# ---- Runtime Stage ----
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Perbaikan keamanan Alpine sering lebih baru daripada image dasarnya
RUN apk upgrade --no-cache

# Non-root user for security
RUN addgroup -S spring && adduser -S spring -G spring

# Storage lokal bukti bayar dibuat saat startup; direktorinya harus bisa ditulis
# user non-root. Mount volume di /app/data supaya file bertahan antar-deploy.
RUN mkdir -p /app/data/blob-store && chown -R spring:spring /app/data
USER spring:spring

# Copy jar from build stage
COPY --from=build /build/target/*.jar app.jar

# Healthcheck (Actuator must be enabled)
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
  CMD wget --no-verbose --tries=1 --spider http://localhost:8081/actuator/health || exit 1

# 8081 = actuator (health, metrik); jangan dibuka ke internet
EXPOSE 8080 8081

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
