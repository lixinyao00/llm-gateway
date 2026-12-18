ARG NODE_IMAGE=node:22-alpine
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-17
ARG JRE_IMAGE=amazoncorretto:17-alpine

FROM ${NODE_IMAGE} AS frontend
WORKDIR /frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN VITE_BUILD_DIR=dist npm run build

FROM ${MAVEN_IMAGE} AS backend
WORKDIR /app
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src/main ./src/main
COPY --from=frontend /frontend/dist ./src/main/resources/static
RUN mvn -B -DskipTests package

FROM ${JRE_IMAGE}
WORKDIR /app
RUN addgroup -S gateway && adduser -S -G gateway gateway
COPY --from=backend /app/target/llm-gateway-1.0.0.jar /app/gateway.jar
USER gateway
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/gateway.jar"]
