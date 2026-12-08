# ==================== Stage 1: Build ====================
FROM eclipse-temurin:11-jdk AS builder
WORKDIR /build

# Install Maven
RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/*

# Cache dependencies first
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source and build
COPY src ./src
RUN mvn package -DskipTests -B

# ==================== Stage 2: Run ====================
FROM eclipse-temurin:11-jre
WORKDIR /app

# Install curl for healthcheck
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*

# Copy the built jar
COPY --from=builder /build/target/*.jar app.jar

# Expose port
EXPOSE 8081

# JVM tuning via environment variable
ENV JAVA_OPTS="-Xms256m -Xmx512m"

# Run with proper signal handling
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
