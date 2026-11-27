# Build context is the repo root: docker build -f order-service/Dockerfile .
FROM eclipse-temurin:21.0.13.1_2-jdk-noble AS build
# unzip: without it the wrapper fetches the tar.gz, which fails the pinned zip checksum.
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
# The reactor needs every module's pom; only common and this service are built.
COPY common common
COPY waiting-room/pom.xml waiting-room/
COPY sale-api/pom.xml sale-api/
COPY order-service/pom.xml order-service/
COPY order-service/src order-service/src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -pl order-service -am package -DskipTests \
 && cp order-service/target/order-service-*.jar /app.jar

FROM eclipse-temurin:21.0.13.1_2-jre-noble
RUN useradd --system --no-create-home app
USER app
COPY --from=build /app.jar /app/app.jar
# 60% of the container's memory for the heap, the rest for what lives outside it (metaspace, code, thread stacks,
# network buffers). At 75%, waiting-room under a long queue grew past its 512 MB and was killed (M8, docs/CHAOS.md).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
