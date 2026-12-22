package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class ClamScanner {
    private final String host;
    private final int port;
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("clam-scan-deadline").factory());

    public ClamScanner(@Value("${app.study-session.clam-host}") String host,
                       @Value("${app.study-session.clam-port}") int port) {
        this.host = host;
        this.port = port;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    public void scan(MultipartFile file) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 4000);
            socket.setSoTimeout(60000);
            // SO_TIMEOUT은 읽기에만 적용된다. 검사기가 전송 도중 멈춰도 요청을 끝낸다.
            var deadline = deadlines.schedule(() -> {
                try { socket.close(); } catch (IOException ignored) { }
            }, 65, TimeUnit.SECONDS);
            try { scanStream(file, socket); }
            finally { deadline.cancel(false); }
        } catch (IOException e) {
            throw SessionErrorCode.FILE_UNAVAILABLE.failure();
        }
    }

    private void scanStream(MultipartFile file, Socket socket) throws IOException {
        try (var input = file.getInputStream()) {
            var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            var buffer = new byte[16 * 1024];
            int length;
            while ((length = input.read(buffer)) != -1) {
                out.writeInt(length);
                out.write(buffer, 0, length);
            }
            out.writeInt(0);
            out.flush();
            var response = new ByteArrayOutputStream();
            var reply = socket.getInputStream();
            int b;
            while ((b = reply.read()) > 0 && response.size() < 1024) response.write(b);
            String result = response.toString(StandardCharsets.UTF_8);
            if (b == 0 && result.equals("stream: OK")) {
                return;
            }
            if (b == 0 && result.endsWith(" FOUND")) {
                throw SessionErrorCode.INFECTED.failure();
            }
        }
        throw SessionErrorCode.FILE_UNAVAILABLE.failure();
    }

    @PreDestroy
    public void close() { deadlines.shutdownNow(); }
}
