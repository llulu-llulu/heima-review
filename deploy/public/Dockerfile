# syntax=docker/dockerfile:1
FROM maven:3.9-eclipse-temurin-17 AS compile
WORKDIR /src
COPY deploy/public/pom.xml deploy/public/pom.xml
COPY deploy/public/src deploy/public/src
COPY hm-dianping/src/main/java/ hm-dianping/src/main/java/
RUN --mount=type=cache,target=/root/.m2 \
    mvn -f deploy/public/pom.xml -B -ntp compile dependency:copy-dependencies

FROM eclipse-temurin:17-jre-alpine AS catalog
WORKDIR /opt/guide
COPY --from=compile /src/deploy/public/target/classes ./classes
COPY --from=compile /src/deploy/public/target/lib ./lib
COPY deploy/public/catalog.json ./
USER 10001:10001
ENTRYPOINT ["java", "-Xms24m", "-Xmx80m", "-XX:+UseSerialGC", "-XX:MaxMetaspaceSize=64m", "-XX:ActiveProcessorCount=1", "-Dfile.encoding=UTF-8", "-cp", "classes:lib/*", "com.hmdp.ai.service.GuideServer", "catalog.json", "--container"]

FROM python:3.13-alpine AS assets
WORKDIR /src
COPY deploy/public/bundle.py deploy/public/catalog.json deploy/public/riding.svg deploy/public/
COPY nginx-1.18.0/html/hmdp/ nginx-1.18.0/html/hmdp/
RUN python deploy/public/bundle.py /public

FROM nginx:stable-alpine AS web
COPY deploy/public/nginx.conf /etc/nginx/nginx.conf
COPY --from=assets /public /srv/guide
USER nginx
ENTRYPOINT ["nginx", "-g", "daemon off;"]
