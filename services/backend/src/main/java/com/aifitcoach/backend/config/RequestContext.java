package com.aifitcoach.backend.config;

/**
 * 一次 HTTP 请求内的共享上下文：请求 ID 与登录用户 ID。
 * 放在 ThreadLocal 而不是 request attribute，是为了让 AiServiceClient 这类
 * 不接触 servlet 对象的组件也能拿到同一个请求 ID，和 AI 服务侧日志对得上。
 * 过滤器在最外层创建并在 finally 里清理，拦截器补充 userId。
 */
public final class RequestContext {

    private static final ThreadLocal<Context> HOLDER = new ThreadLocal<>();

    private RequestContext() {
    }

    public static final class Context {
        private String requestId;
        private Long userId;

        public String getRequestId() {
            return requestId;
        }

        public void setRequestId(String requestId) {
            this.requestId = requestId;
        }

        public Long getUserId() {
            return userId;
        }

        public void setUserId(Long userId) {
            this.userId = userId;
        }
    }

    public static Context get() {
        return HOLDER.get();
    }

    /** 已登录场景取 userId，未登录不会走到（拦截器保证） */
    public static Long requireUserId() {
        Context ctx = HOLDER.get();
        if (ctx == null || ctx.getUserId() == null) {
            throw new IllegalStateException("请求上下文里没有 userId，拦截器没有生效？");
        }
        return ctx.getUserId();
    }

    public static String requestId() {
        Context ctx = HOLDER.get();
        return ctx == null ? null : ctx.getRequestId();
    }

    public static void set(Context ctx) {
        HOLDER.set(ctx);
    }

    public static void clear() {
        HOLDER.remove();
    }
}
