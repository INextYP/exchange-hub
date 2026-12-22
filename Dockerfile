# One image definition for both applications: --build-arg MODULE=app | emulator.
# Builds from source with the Gradle wrapper, so a clean clone needs nothing but Docker.
FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
COPY . .
ARG MODULE
RUN test -n "$MODULE" && ./gradlew ":${MODULE}:bootJar" --no-daemon --console=plain -x test \
    && cp "$(ls "${MODULE}"/build/libs/*.jar | grep -v -- -plain)" /src/app.jar

FROM eclipse-temurin:25-jre-noble
ARG MODULE
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --no-create-home exchangehub
COPY --from=build /src/app.jar /opt/exchange-hub/app.jar
USER exchangehub
ENTRYPOINT ["java", "-jar", "/opt/exchange-hub/app.jar"]
