# ---- etapa 1: compila o projeto (Maven + JDK 17) ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
# baixa as dependencias numa camada propria: so refaz se o pom.xml mudar
RUN mvn -B -q dependency:go-offline || true
COPY src ./src
RUN mvn -B -q package -DskipTests

# ---- etapa 2: imagem final, so com o JRE e o jar ----
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/target/agencia-1.0.0.jar app.jar
# estado e logs ficam num volume (sobrevivem a recriacao do container)
ENV DATA_DIR=/dados
VOLUME /dados
# limita a memoria de cada JVM: sao 3 agencias na mesma maquina
CMD ["java", "-Xmx256m", "-jar", "app.jar"]
