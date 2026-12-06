package com.aifitcoach.backend.support;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 用 JDK 自带的 HttpServer 做的假服务：给 AI 客户端和微信客户端的测试用。
 * 每次请求都先把请求体读完再应答，否则客户端可能先写请求体就遇到连接被关。
 */
public final class FakeHttpServer implements AutoCloseable {

    public record Response(int status, String body, String contentType) {
        public Response(int status, String body) {
            this(status, body, "application/json");
        }

        public static Response json(int status, String body) {
            return new Response(status, body);
        }

        /** 微信的 jscode2session 就是这样应答的：内容是 JSON，Content-Type 却是 text/plain */
        public static Response jsonAsText(int status, String body) {
            return new Response(status, body, "text/plain");
        }
    }

    /** 应答逻辑；可以 sleep 来模拟慢响应 */
    public interface Responder {
        Response respond() throws Exception;
    }

    /**
     * 流式应答（SSE）：拿到输出流后自己写、自己 flush。响应头是 200 + text/event-stream，分块传输，
     * 所以写一半停住时客户端能先收到前面的部分——用来验证「边收到边处理」和中途停住时的超时
     */
    public interface StreamWriter {
        void write(OutputStream out) throws Exception;
    }

    public record Request(String method, String path, String query, Headers headers, String body) {
    }

    private final HttpServer server;
    private final String baseUrl;
    private final Responder responder;
    private final StreamWriter streamWriter;
    private final AtomicReference<Request> last = new AtomicReference<>();

    private FakeHttpServer(Responder responder, StreamWriter streamWriter) throws IOException {
        this.responder = responder;
        this.streamWriter = streamWriter;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            last.set(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders(), body));
            if (streamWriter != null) {
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                // 长度传 0 表示分块传输
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    streamWriter.write(ignoringClosedClient(out));
                } catch (IOException | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("假服务流式应答失败", e);
                }
                exchange.close();
                return;
            }
            Response response;
            try {
                // HttpHandler 只允许抛 IOException；应答逻辑里别的受检异常在这里包一层
                response = responder.respond();
            } catch (IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("假服务应答失败", e);
            }
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", response.contentType());
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public static FakeHttpServer start(Responder responder) throws IOException {
        return new FakeHttpServer(responder, null);
    }

    public static FakeHttpServer start(Response fixed) throws IOException {
        return start(() -> fixed);
    }

    /** 按到达顺序逐块写出、每块 flush 的 SSE 假应答；块之间可以 sleep 来模拟慢响应和停住 */
    public static FakeHttpServer startStream(StreamWriter writer) throws IOException {
        return new FakeHttpServer(() -> new Response(200, ""), writer);
    }

    /** 一次写出一个 SSE 事件（data: <json> 加空行），写完立刻 flush */
    public static void sse(OutputStream out, String eventJson) throws IOException {
        out.write(("data: " + eventJson + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** 客户端先断开时写入会抛 IOException；对假服务来说这不算错（超时、断开的用例里都会出现） */
    private static OutputStream ignoringClosedClient(OutputStream out) {
        return new OutputStream() {
            @Override
            public void write(int b) {
                try {
                    out.write(b);
                } catch (IOException ignored) {
                    // 客户端已经不在了
                }
            }

            @Override
            public void write(byte[] bytes, int off, int len) {
                try {
                    out.write(bytes, off, len);
                } catch (IOException ignored) {
                    // 客户端已经不在了
                }
            }

            @Override
            public void flush() {
                try {
                    out.flush();
                } catch (IOException ignored) {
                    // 客户端已经不在了
                }
            }
        };
    }

    public String baseUrl() {
        return baseUrl;
    }

    public Request lastRequest() {
        return last.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** 拿一个现在没人监听的端口：先占住再放开 */
    public static String closedPortUrl() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, new InetSocketAddress("127.0.0.1", 0).getAddress())) {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }
    }

    /** 交给需要拿到 server 引用的调用方（例如要在闭包里读 baseUrl 时） */
    public static FakeHttpServer starting(Consumer<FakeHttpServer> onReady) throws IOException {
        FakeHttpServer server = new FakeHttpServer(() -> new Response(200, "{}"), null);
        onReady.accept(server);
        return server;
    }
}
