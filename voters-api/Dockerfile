# Voters API and web UI image, built from the repository root by bin/build-images.sh:
#   docker build -f voters-api/Dockerfile -t voters-api .
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY voters-api/pom.xml voters-api/
# The root pom's other module, which Maven reads but doesn't build here
COPY simulator/api/pom.xml simulator/api/
# Download the dependencies in their own layer, so source changes don't download them again
RUN mvn -B -q -pl voters-api -am dependency:go-offline
COPY voters-api/src voters-api/src
RUN mvn -B -q -pl voters-api -am package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin voters
COPY --from=build /src/voters-api/target/voters-api-*.jar /app/voters-api.jar
# The New Relic Java agent and its configuration, loaded by run-java.sh when NEW_RELIC_AGENT_ENABLED is true, see
# newrelic/newrelic.yml
COPY --from=build /src/voters-api/target/newrelic/newrelic-agent.jar /app/newrelic/newrelic-agent.jar
COPY newrelic/newrelic.yml /app/newrelic/newrelic.yml
COPY newrelic/run-java.sh /app/run-java.sh
USER 10001
# The API, and the management port: health checks and metrics
EXPOSE 8080 8081
ENTRYPOINT ["/app/run-java.sh", "/app/voters-api.jar"]
