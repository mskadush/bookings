# syntax=docker/dockerfile:1
# One image for the API and the outbox worker; Compose picks the main class with `command:`.
# ---- OTel agent (pinned) ----
FROM eclipse-temurin:21-jdk-noble AS agent
ADD --chmod=644 --checksum=sha256:4cff4ab46179260a61fc0d884f3f170cfbd9d2962dd260be2cff31262d0c7618 https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.11.0/opentelemetry-javaagent.jar /otel/agent.jar

# ---- Build ----
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /app
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY api-model api-model
COPY src src
# The GitHub Packages credentials (gh.user, gh.token) come from a build secret, never from a layer.
RUN --mount=type=secret,id=gradle_props,target=/root/.gradle/gradle.properties,required=true \
    ./gradlew installDist --no-daemon -x test

# ---- Runtime (same JDK image: one image fewer to provide; wget from busybox-free noble is replaced by bash /dev/tcp) ----
FROM eclipse-temurin:21-jdk-noble AS runtime
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /app/build/install/booking/lib ./lib
COPY --from=agent /otel/agent.jar /otel/agent.jar
USER app
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-javaagent:/otel/agent.jar -XX:MaxRAMPercentage=75"
HEALTHCHECK --interval=5s --timeout=3s --start-period=30s --retries=5 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /healthz HTTP/1.0\r\n\r\n" >&3 && head -1 <&3 | grep -q 200'
ENTRYPOINT ["java", "-cp", "/app/lib/*"]
CMD ["booking.MainKt"]
