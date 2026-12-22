FROM amazoncorretto:21-alpine@sha256:600e99e39da14b6a909027a924136c423e9334cb7347a8a77d5908bdaa3011b7

RUN addgroup -S -g 10001 tp2intervals \
    && adduser -S -D -H -u 10001 -G tp2intervals tp2intervals \
    && mkdir /app /data \
    && chown 10001:10001 /data

ARG JAR_PATH='boot/build/libs/tp2intervals.jar'
COPY --chmod=0444 $JAR_PATH /app/app.jar
ENV SPRING_DATASOURCE_URL=jdbc:sqlite:/data/tp2intervals.sqlite \
    LOGGING_FILE_NAME=/data/tp2intervals.log
WORKDIR /data
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
