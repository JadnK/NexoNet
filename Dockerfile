# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew build --no-daemon -x test

FROM eclipse-temurin:21-jre
RUN groupadd --system nexonet \
 && useradd --system --gid nexonet --home-dir /data --shell /usr/sbin/nologin nexonet \
 && mkdir -p /data /opt/nexonet \
 && chown nexonet:nexonet /data
COPY --from=build /src/nexonet-node/build/libs/NexoNet-*.jar /opt/nexonet/NexoNet.jar
USER nexonet
WORKDIR /data
VOLUME /data
EXPOSE 8080 25565 2560
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-Xms256m", "-Xmx768m", "-jar", "/opt/nexonet/NexoNet.jar", "--data", "/data"]
