# 前端镜像。构建上下文是仓库根目录，命令见 infra/README.md。
# 第一阶段构建 H5，第二阶段用 nginx 托管，并把 /api/ 转发给业务后端。

FROM node:22-alpine AS build
# 国内网络用 npmmirror，其他网络在构建时加 --build-arg NPM_REGISTRY=... 覆盖
ARG NPM_REGISTRY=https://registry.npmmirror.com
WORKDIR /app

COPY apps/miniapp/package.json apps/miniapp/package-lock.json ./
RUN npm ci --registry=${NPM_REGISTRY}
COPY apps/miniapp ./

# 服务器上 H5 和接口同源（nginx 把 /api 转发给业务后端），所以用相对地址，不写死主机名和端口。
# 微信小程序不走 nginx 同源，要另外用绝对地址构建，见 infra/README.md。
ARG VITE_API_BASE_URL=/api/v1
ENV VITE_API_BASE_URL=${VITE_API_BASE_URL}
RUN npm run build:h5


FROM nginx:1.27-alpine
COPY infra/docker/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/build/h5 /usr/share/nginx/html
EXPOSE 80
