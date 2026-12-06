#!/usr/bin/env bash
# 在 Ubuntu Server 上安装 Docker Engine 和 compose 插件，并配置国内镜像加速。只需要运行一次。
# 用法（普通用户，需要能执行 sudo）：bash infra/scripts/install-docker.sh
#
# 为什么用阿里云的 apt 源：服务器上访问不了 download.docker.com。
# 为什么要配镜像加速：服务器上直连不了 Docker Hub，不配的话 mysql、nginx 这些基础镜像拉不下来。
set -euo pipefail

APT_MIRROR="${DOCKER_APT_MIRROR:-https://mirrors.aliyun.com/docker-ce/linux/ubuntu}"
# 2026-12-05 在服务器上实测可用的两个公共加速站；都失效时换成别的，然后 sudo systemctl restart docker
REGISTRY_MIRRORS='["https://docker.m.daocloud.io", "https://docker.1ms.run"]'

if command -v docker >/dev/null 2>&1; then
    echo "==> Docker 已经安装：$(docker --version)"
else
    echo "==> 安装 Docker（apt 源：$APT_MIRROR）"
    sudo apt-get update
    sudo apt-get install -y ca-certificates curl
    sudo install -m 0755 -d /etc/apt/keyrings
    curl -fsSL "$APT_MIRROR/gpg" | sudo tee /etc/apt/keyrings/docker.asc >/dev/null
    sudo chmod a+r /etc/apt/keyrings/docker.asc
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] $APT_MIRROR $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
        | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
    sudo apt-get update
    sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi

echo "==> 配置镜像加速"
if [ -f /etc/docker/daemon.json ]; then
    echo "/etc/docker/daemon.json 已存在，没有覆盖。请确认它的 registry-mirrors 里有：$REGISTRY_MIRRORS"
else
    sudo mkdir -p /etc/docker
    printf '{\n  "registry-mirrors": %s\n}\n' "$REGISTRY_MIRRORS" | sudo tee /etc/docker/daemon.json >/dev/null
fi

echo "==> 把当前用户加入 docker 组（之后用 docker 不需要 sudo）"
if ! id -nG "$USER" | tr ' ' '\n' | grep -qx docker; then
    sudo usermod -aG docker "$USER"
fi

sudo systemctl enable --now docker
sudo systemctl restart docker

echo "==> 验证"
docker --version
docker compose version
echo "拉一个测试镜像，确认镜像加速可用……"
# 组权限要重新登录才生效，所以这里用 sudo 验证
sudo docker run --rm hello-world | sed -n '1,3p'
echo
echo "完成。重新登录一次（或者执行 newgrp docker），之后 docker 命令就不需要 sudo 了。"
