# The simulator's API and web UI image, voters-sim-api, built from the repository root by bin/build-images.sh:
#   docker build -f simulator/Dockerfile -t voters-sim-api .
# The UI is built with Vite and served by sim-api at /simulator. It uses the voters UI's chamber drawing and styles.
FROM node:22-alpine AS ui
WORKDIR /src
COPY voters-api/src/main/resources/static voters-api/src/main/resources/static
COPY simulator/ui/package.json simulator/ui/package-lock.json simulator/ui/
RUN cd simulator/ui && npm ci --no-audit --no-fund --loglevel=error
COPY simulator/ui simulator/ui
RUN cd simulator/ui && npm run build

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY voters-api/pom.xml voters-api/
COPY simulator/api/pom.xml simulator/api/
# Download the dependencies in their own layer, so source changes don't download them again
RUN mvn -B -q -pl simulator/api -am dependency:go-offline
COPY simulator/api/src simulator/api/src
COPY --from=ui /src/simulator/ui/dist simulator/api/src/main/resources/static/simulator
RUN mvn -B -q -pl simulator/api -am package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin simulator
COPY --from=build /src/simulator/api/target/sim-api-*.jar /app/sim-api.jar
# The New Relic Java agent and its configuration, loaded by run-java.sh when NEW_RELIC_AGENT_ENABLED is true, see
# newrelic/newrelic.yml
COPY --from=build /src/simulator/api/target/newrelic/newrelic-agent.jar /app/newrelic/newrelic-agent.jar
COPY newrelic/newrelic.yml /app/newrelic/newrelic.yml
COPY newrelic/run-java.sh /app/run-java.sh
USER 10001
# The API, and the management port: health checks and metrics
EXPOSE 8080 8081
ENTRYPOINT ["/app/run-java.sh", "/app/sim-api.jar"]
