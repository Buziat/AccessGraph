# Builds the page, then the application, then a small image with only the result.
FROM node:24-slim AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web .
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS app
WORKDIR /src
COPY pom.xml .
COPY engine engine
COPY app app
COPY --from=web /web/dist web/dist
# The tests need a database. They run before a commit, not here.
RUN mvn -B -ntp package -DskipTests && java -Djarmode=tools -jar app/target/app-0.1.0.jar extract --destination /app

FROM eclipse-temurin:21-jre
RUN useradd --system accessgraph
WORKDIR /app
COPY --from=app /app .
ENV SPRING_PROFILES_ACTIVE=hosted JAVA_TOOL_OPTIONS="-Xmx256m -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
# Starts once without a database and records the classes it loads. Starting from that record needs far less processor time.
RUN java -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh -Dspring.flyway.enabled=false -jar app-0.1.0.jar
USER accessgraph
CMD ["java", "-XX:SharedArchiveFile=app.jsa", "-jar", "app-0.1.0.jar"]
