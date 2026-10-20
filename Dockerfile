# syntax=docker/dockerfile:1

# ---- Build -----------------------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src

# Dependencies first, so editing source code does not re-download them.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -B -q dependency:go-offline

COPY src src
# Tests need Docker (Testcontainers) and run in CI instead.
RUN ./mvnw -B -q -DskipTests package \
    && java -Djarmode=tools -jar target/app.jar extract --destination /app

# ---- Runtime ---------------------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app && chown app:app /app
USER app

# Sized for Render's free tier (512 MB, 0.1 CPU). Roughly: 224 MB heap + ~110 MB metaspace + code cache, thread
# stacks and JVM overhead, leaving headroom below the container limit.
#  - SerialGC: the smallest footprint, and no benefit from a parallel collector on a tenth of a CPU.
#  - TieredStopAtLevel=1: C1 only. Far less CPU spent compiling, which shortens cold starts; peak throughput
#    does not matter for a demo that is waiting on an LLM most of the time.
#  - ExitOnOutOfMemoryError: crash and let Render restart the container rather than limp along.
ENV JAVA_OPTS="-Xms64m -Xmx224m -Xss512k -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=48m \
-XX:MaxDirectMemorySize=32m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:+ExitOnOutOfMemoryError"

COPY --from=build --chown=app:app /app ./

# Class Data Sharing: start the app once at build time, until the Spring context is refreshed, and archive the
# loaded classes. On a 0.1 CPU box class loading dominates startup, so the archive cuts the cold start noticeably.
# Flyway is off because no database is reachable during the build; nothing else connects before the context is
# refreshed (the connection pool is lazy, the job worker only starts afterwards).
RUN java $JAVA_OPTS -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh \
        -Dspring.flyway.enabled=false -jar app.jar

EXPOSE 8080
# Render sets PORT; application.yml reads it. exec makes java PID 1 so it receives SIGTERM (graceful shutdown).
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -XX:SharedArchiveFile=app.jsa -jar app.jar"]
