package it.touchinformatica.xmleditor.testsupport;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Server HTTP minimale su {@link ServerSocket} per i test: serve un corpo
 * testuale per percorso esatto, 404 altrimenti. Niente
 * {@code com.sun.net.httpserver} (modulo {@code jdk.httpserver} non letto
 * dal modulo del progetto) e niente dipendenze nuove.
 */
public final class LocalHttpServer implements AutoCloseable {

    private final ServerSocket serverSocket;
    private final Map<String, String> bodies;
    private final Thread thread;
    private volatile boolean closed;

    public LocalHttpServer(Map<String, String> bodies) throws IOException {
        this.bodies = Map.copyOf(bodies);
        this.serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        this.thread = new Thread(this::serveLoop, "local-http-test-server");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String url(String path) {
        return "http://127.0.0.1:" + port() + path;
    }

    private void serveLoop() {
        while (!closed) {
            try {
                Socket socket = serverSocket.accept();
                handle(socket);
            } catch (IOException e) {
                if (closed) return;
            }
        }
    }

    private void handle(Socket socket) {
        try (socket) {
            BufferedReader in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String requestLine = in.readLine();
            String header;
            while ((header = in.readLine()) != null && !header.isEmpty()) {
                // intestazioni della richiesta: ignorate
            }
            String path = "";
            if (requestLine != null) {
                String[] parts = requestLine.split(" ");
                if (parts.length >= 2) path = parts[1];
            }
            String body = bodies.get(path);
            byte[] bodyBytes = (body == null ? "not found" : body)
                .getBytes(StandardCharsets.UTF_8);
            String status = body == null ? "404 Not Found" : "200 OK";
            OutputStream out = socket.getOutputStream();
            String head = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: application/xml\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(bodyBytes);
            out.flush();
        } catch (IOException ignored) {
            // client sparito: irrilevante per il test
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        serverSocket.close();
    }
}
