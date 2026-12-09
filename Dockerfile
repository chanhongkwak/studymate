# 1단계: Java 21로 실행 JAR 빌드
FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace

COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
COPY src/main ./src/main

# Windows 줄바꿈을 정리하고 Linux 실행 권한 부여
RUN sed -i 's/\r$//' gradlew \
    && chmod +x gradlew

RUN ./gradlew bootJar --no-daemon


# 2단계: 빌드한 JAR 실행
FROM eclipse-temurin:21-jre-jammy

WORKDIR /app

# 관리자(root)가 아닌 앱 전용 사용자 생성
RUN groupadd --system app \
    && useradd --system --gid app --no-create-home app

COPY --from=build /workspace/build/libs/*.jar /app/app.jar

USER app

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
