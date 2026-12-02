# syntax=docker/dockerfile:1
# Imagem do ingressos-service. Build a partir da RAIZ do repositório:
#   docker build -f ingressos-service/Dockerfile -t ingressos-service .

# ---------- Estágio 1: compilação ----------
# O estágio de build é IDÊNTICO nos quatro Dockerfiles Java (compila o reator inteiro).
# Assim, ao construir as imagens em sequência na mesma máquina (Cloud Build), o Docker
# reaproveita a camada do primeiro build e o Maven roda uma vez só.
# Usa a imagem com glibc (Ubuntu): o protoc baixado pelo Maven não roda no Alpine.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    sed -i 's/\r$//' mvnw && chmod +x mvnw && \
    ./mvnw -B -q -DskipTests package

# ---------- Estágio 2: execução ----------
# Só o JRE (sem compilador, Maven nem código-fonte), sobre Alpine.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# Dependências primeiro e o jar do serviço por último: numa mudança de código, só a
# última camada (poucos KB) muda e precisa subir para o Artifact Registry.
COPY --from=build /src/ingressos-service/target/lib ./lib
COPY --from=build /src/ingressos-service/target/ingressos-service-1.0.0-SNAPSHOT.jar app.jar
# Heap proporcional à memória do contêiner; GC serial (instância com 1 vCPU);
# sai na hora em caso de falta de memória para o Cloud Run subir outra instância.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -XX:TieredStopAtLevel=1 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
# Sem root dentro do contêiner.
USER 10001
# Porta: $PORT no Cloud Run (8080); GRPC_PORT=50051 no docker compose.
EXPOSE 8080 50051
ENTRYPOINT ["java", "-jar", "app.jar"]
