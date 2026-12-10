FROM gcr.io/distroless/java25-debian13:nonroot@sha256:e454818818bd9011922d3f4c2636f824b1cd1f0b0a969ceef92e299d1e82c34b
ARG APP_USER_HOME=/home/nonroot
WORKDIR ${APP_USER_HOME}
ENV JDK_JAVA_OPTIONS="-XX:+UseCompactObjectHeaders"
COPY ./target/server-*.jar app.jar
CMD ["app.jar"]
