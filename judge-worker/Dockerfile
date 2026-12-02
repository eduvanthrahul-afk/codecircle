# The worker starts sibling containers, so it needs the host's Docker socket:
#   -v /var/run/docker.sock:/var/run/docker.sock
# That socket is root-equivalent on the host; run judge workers on dedicated machines.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN chmod +x mvnw && ./mvnw -q -B package -DskipTests

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends docker.io && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/target/judge-worker-*.jar /app/judge-worker.jar
CMD ["java", "-jar", "/app/judge-worker.jar"]
