FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f

RUN groupadd --system --gid 10001 tp2intervals \
    && useradd --system --uid 10001 --gid tp2intervals --no-create-home tp2intervals \
    && install -d -m 0755 /app \
    && install -d -o 10001 -g 10001 -m 0750 /data

ARG JAR_PATH='boot/build/libs/tp2intervals.jar'
COPY --chmod=0444 $JAR_PATH /app/app.jar
ENV SPRING_DATASOURCE_URL=jdbc:sqlite:/data/tp2intervals.sqlite \
    LOGGING_FILE_NAME=/data/tp2intervals.log
WORKDIR /data
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
