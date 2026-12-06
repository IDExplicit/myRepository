# 业务后端镜像。构建上下文是仓库根目录，命令见 infra/README.md。
# 第一阶段用 Maven 构建（会按 contracts/ai-service.openapi.json 生成 AI 客户端），第二阶段只带 JRE。

FROM maven:3.9-eclipse-temurin-17 AS build
# 第一阶段用 root 运行。依赖缓存只挂在 repository 子目录上：挂整个 .m2 会把上面拷进去的 settings.xml 挡住
COPY infra/docker/maven-settings.xml /root/.m2/settings.xml
WORKDIR /build

# 先只拷 pom 下载依赖：代码变了、依赖没变时这一层可以直接复用
COPY services/backend/pom.xml services/backend/pom.xml
RUN --mount=type=cache,target=/root/.m2/repository mvn -q -B -f services/backend/pom.xml dependency:go-offline

# 契约和后端源码保持与仓库里相同的相对位置（pom 里按 ../../contracts 找契约文件）
COPY contracts contracts
COPY services/backend/src services/backend/src
RUN --mount=type=cache,target=/root/.m2/repository mvn -q -B -f services/backend/pom.xml -DskipTests package


FROM eclipse-temurin:17-jre-jammy
ENV TZ=Asia/Shanghai
# 日期解析、会话过期都依赖时区，服务器上固定用北京时间；镜像里没有 tzdata 以外的配置，JVM 读 TZ 即可
RUN useradd --create-home --uid 1000 appuser \
    && mkdir -p /app/data \
    && chown -R appuser /app
WORKDIR /app
COPY --from=build /build/services/backend/target/backend-0.1.0.jar /app/app.jar

USER appuser
EXPOSE 8080
# 容器内存上限由编排文件决定，JVM 按上限的 75% 作为堆内存
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
