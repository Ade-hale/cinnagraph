# Cinnagraph — single-jar Spring runtime graph, JDK 17+.
#   docker build -t cinnagraph .
#   docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
#   docker run --rm -v "$PWD:/work" cinnagraph diff-impact /work --base HEAD~1
# The image is published only after the public repository and first
# release exist; until then build it locally from this Dockerfile.

FROM eclipse-temurin:17-jdk AS build
WORKDIR /build
COPY build.sh ./
COPY src ./src
RUN JAVA_HOME=/opt/java/openjdk ./build.sh

FROM eclipse-temurin:17-jre
RUN groupadd --system --gid 10001 cinnagraph \
 && useradd --system --uid 10001 --gid cinnagraph --home-dir /work cinnagraph \
 && mkdir -p /work /opt/cinnagraph \
 && chown cinnagraph:cinnagraph /work
COPY --from=build /build/cinnagraph.jar /opt/cinnagraph/cinnagraph.jar
USER cinnagraph
WORKDIR /work
ENTRYPOINT ["java", "-jar", "/opt/cinnagraph/cinnagraph.jar"]
CMD ["--version"]
