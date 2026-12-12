FROM maven:3.9-eclipse-temurin-11 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM eclipse-temurin:11-jre-alpine
WORKDIR /app
RUN addgroup -S hmdp && adduser -S -G hmdp hmdp \
    && mkdir -p /data/imgs && chown hmdp:hmdp /data/imgs
COPY --from=build /build/target/hm-dianping-*.jar app.jar
USER hmdp
EXPOSE 8081
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "app.jar"]
