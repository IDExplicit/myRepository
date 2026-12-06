# AI 服务镜像。构建上下文是仓库根目录，命令见 infra/README.md。
FROM python:3.12-slim

# 依赖按 requirements.lock 精确安装（由 pip freeze 导出），保证服务器上和本机一致。
# 国内网络用清华镜像源，其他网络在构建时加 --build-arg PIP_INDEX_URL=... 覆盖。
ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple
ENV PIP_INDEX_URL=${PIP_INDEX_URL} \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    TZ=Asia/Shanghai

WORKDIR /app/services/ai
COPY services/ai/requirements.lock ./
RUN pip install --no-cache-dir -r requirements.lock

# 代码放在和仓库里相同的相对位置：AI 服务按自身路径推算数据目录（仓库根目录下的 data/），
# 所以镜像里是 /app/data，编排文件把卷挂在这里。
COPY services/ai/pyproject.toml ./
COPY services/ai/app ./app

# 不用 root 运行；数据目录要先建好并交给运行用户
RUN useradd --create-home appuser \
    && mkdir -p /app/data \
    && chown -R appuser /app
USER appuser

EXPOSE 8000
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/healthz', timeout=4)"

# 服务无状态，单进程足够个人使用；--proxy-headers 让日志里记录的是反向代理传来的请求头
CMD ["python", "-m", "uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--proxy-headers"]
