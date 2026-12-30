# 多阶段构建 mytv-router-agent（软路由辅助服务）
FROM rust:1-alpine AS builder
RUN apk add --no-cache musl-dev
WORKDIR /build
COPY router-agent/ ./router-agent/
WORKDIR /build/router-agent
# 内网辅助服务默认 http，编译纯 musl 静态二进制，便于在任何 arm64/x86_64 Docker 上直接跑
RUN cargo build --release

FROM alpine:3.20
# 按需安装脚本解释器；若只使用频道聚合与 EPG 功能，可把下一行精简为只装 ca-certificates
RUN apk add --no-cache ca-certificates python3 php83 nodejs && \
    addgroup -g 10001 mtv && adduser -D -u 10001 -G mtv mtv

WORKDIR /app
COPY --from=builder /build/router-agent/target/release/mytv-router-agent /usr/local/bin/mytv-router-agent

# 非 root 运行；仅内存缓存，不挂载任何宿主机数据卷，不磨损 eMMC
USER 10001:10001
EXPOSE 21088

ENV MH_LISTEN=0.0.0.0:21088 \
    MH_SCRIPTS_DIR=/app/scripts \
    MH_CACHE_TTL_SECS=120

HEALTHCHECK --interval=60s --timeout=5s --retries=3 \
  CMD wget -q -O - http://127.0.0.1:21088/health || exit 1

ENTRYPOINT ["/usr/local/bin/mytv-router-agent"]
