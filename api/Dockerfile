# The API as an image: Java, the C library it needs, and the jar. There is no shell, no package manager and no OpenSSL
# in it. Whoever breaks in finds no tools, and the holes that turn up in those every month are not ours to mend.
#
# Gradle has built and tested the jar before, so this only lays it out. Nothing runs here on the platform of the image
# itself, so any machine can build the one for Graviton, without emulation.

# Twice the same image: for the machine that will run it, and for the one that builds. In an ARG it would stand here
# only once, but Dependabot does not look there.
FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS java

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS layers
WORKDIR /work
COPY api/build/libs/api.jar .
RUN java -Djarmode=tools -jar api.jar extract --layers --destination layers
# What Alpine says about the C library. With it, ci/scan.sh sees the one thing of Alpine that is left.
COPY --from=java /lib/apk/db/installed .
RUN awk 'BEGIN { RS = ""; ORS = "\n\n" } /(^|\n)P:musl\n/' installed > musl && grep -q '^P:musl$' musl
# Wherever this runs, /tmp is in memory and has the permissions of this folder. Without it, Docker makes one that only
# root can write to, and uses that from the second start of a container on.
RUN mkdir -p files/tmp && chmod 1777 files/tmp

FROM scratch
COPY --from=java /etc/alpine-release /etc/os-release /etc/
COPY --from=layers /work/musl /lib/apk/db/installed
COPY --from=layers /work/files/ /
COPY --from=java /lib/ld-musl-*.so.1 /lib/
COPY --from=java /opt/java/openjdk /opt/java
# RDS signs with certificates of its own, which Java does not know. See the address of the database in infra/platform.
COPY schema/rds-ca.pem /opt/pos/rds-ca.pem
# Libraries first: they change rarely, so a new release is only its last layer.
COPY --from=layers /work/layers/dependencies/ /opt/pos/
COPY --from=layers /work/layers/application/ /opt/pos/

USER 10001:10001
EXPOSE 8080 8081
# Half for the heap. Classes, compiled code and threads want almost 300 MB on top of it, however small the heap is.
# Out of memory, the JVM ends and gets a new start. Half alive it would only take requests and fail them.
# G1 had by far the shortest pauses of the three, see docs/performance.md. On a small machine Java takes another one.
ENTRYPOINT ["/opt/java/bin/java", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "-XX:+UseG1GC", \
  "-jar", "/opt/pos/api.jar"]
