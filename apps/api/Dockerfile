FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY gradle/ gradle/
COPY gradlew build.gradle settings.gradle ./
COPY src/ src/
# Packaging only. DB-backed JUnit/build validation stays in the existing isolated CI.
# Retain verified Wrapper/dependency downloads across failed build steps.
RUN --mount=type=cache,id=automation-portal-api-gradle,target=/root/.gradle,sharing=locked \
    bash ./gradlew --no-daemon --console=plain --stacktrace --max-workers=1 \
    "-Dorg.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=256m" bootJar \
    && mkdir /out && cp build/libs/*.jar /out/app.jar

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
COPY --from=build --chown=10001:10001 /out/app.jar /app/app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
