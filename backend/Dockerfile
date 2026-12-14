FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
RUN apk add --no-cache curl
COPY gradlew .
COPY gradle gradle
COPY build.gradle settings.gradle ./
# Cache Gradle distro & dependencies before copying src; fall back to Happy-Eyeballs curl
# if the JVM wrapper hits a blackholed GitHub CDN IP (185.199.109.133).
RUN ./gradlew --version --no-daemon || ( \
      curl --fail --location --retry 3 --connect-timeout 5 -o /tmp/gradle.zip \
        https://services.gradle.org/distributions/gradle-9.5.1-bin.zip && \
      mkdir -p /opt/gradle && unzip -q /tmp/gradle.zip -d /opt/gradle && rm -f /tmp/gradle.zip \
    )
RUN if [ -x /opt/gradle/gradle-9.5.1/bin/gradle ]; then GRADLE=/opt/gradle/gradle-9.5.1/bin/gradle; else GRADLE=./gradlew; fi && \
    $GRADLE dependencies --no-daemon >/dev/null 2>&1 || true
COPY src src
RUN if [ -x /opt/gradle/gradle-9.5.1/bin/gradle ]; then GRADLE=/opt/gradle/gradle-9.5.1/bin/gradle; else GRADLE=./gradlew; fi && \
    $GRADLE bootJar -x test --no-daemon

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S gridsync && adduser -S gridsync -G gridsync
WORKDIR /app
COPY --from=build --chown=gridsync:gridsync /app/build/libs/*.jar app.jar
USER gridsync
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=25s --retries=3 CMD wget -qO- http://127.0.0.1:8080/ready || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
