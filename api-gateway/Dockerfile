# syntax=docker/dockerfile:1
# Imagem do api-gateway (Spring Boot). Build a partir da RAIZ do repositório:
#   docker build -f api-gateway/Dockerfile -t api-gateway .

# ---------- Estágio 1: compilação ----------
# Idêntico ao dos serviços gRPC: o Docker reaproveita a camada entre as imagens.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    sed -i 's/\r$//' mvnw && chmod +x mvnw && \
    ./mvnw -B -q -DskipTests package

# ---------- Estágio 2: separação em camadas ----------
# O jar do Spring Boot é aberto em camadas (dependências, loader, snapshots, aplicação).
# Cada uma vira uma camada da imagem: mudar o código só troca a camada "application".
FROM eclipse-temurin:21-jdk AS camadas
WORKDIR /extrair
COPY --from=build /src/api-gateway/target/api-gateway-1.0.0-SNAPSHOT.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination saida

# ---------- Estágio 3: execução ----------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=camadas /extrair/saida/dependencies/ ./
COPY --from=camadas /extrair/saida/spring-boot-loader/ ./
COPY --from=camadas /extrair/saida/snapshot-dependencies/ ./
COPY --from=camadas /extrair/saida/application/ ./
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
USER 10001
# $PORT no Cloud Run; 8080 por padrão.
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
