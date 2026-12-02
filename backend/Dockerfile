FROM eclipse-temurin:21-jre-jammy

RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --home-dir /app app \
    && install -d -o app -g app -m 0700 /app/runtime/mcp-keys

WORKDIR /app
COPY target/lm-platform-backend-*.jar /app/app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
