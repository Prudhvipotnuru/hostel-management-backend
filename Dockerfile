# One image serves the SPA and the API from the same origin, so the refresh
# cookie stays first-party and there is no CORS to configure.

# ---- frontend ----
FROM node:20-alpine AS frontend
ARG FRONTEND_REPO=https://github.com/Prudhvipotnuru/hostel-management-frontend.git
ARG FRONTEND_REF=master
RUN apk add --no-cache git
WORKDIR /src
RUN git clone --depth 1 --branch "$FRONTEND_REF" "$FRONTEND_REPO" .
# same-origin: the SPA calls /api/v1 on whatever host it was served from
ENV VITE_API_BASE_URL=/api/v1
RUN npm ci --no-audit --no-fund && npm run build

# ---- backend ----
FROM maven:3.9-eclipse-temurin-21 AS backend
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
COPY --from=frontend /src/dist ./src/main/resources/static
RUN mvn -B -q package -DskipTests

# ---- runtime ----
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=backend /app/target/hms-0.0.1-SNAPSHOT.jar app.jar
# 512 MB free instances: leave headroom for metaspace and the JVM itself.
# Render injects PORT and expects the app to listen on it; Spring Boot defaults
# to 8080, so bind explicitly. exec keeps SIGTERM reaching the JVM.
ENV PORT=8080
ENTRYPOINT ["sh", "-c", "exec java -Xmx320m -XX:MaxMetaspaceSize=128m -jar app.jar --server.port=${PORT:-8080}"]
