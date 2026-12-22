package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.studysession.error.SessionErrorCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

class ClamScannerTest {
    @ParameterizedTest
    @ValueSource(strings={"stream: OK","stream: Test-Signature FOUND","INSTREAM size limit exceeded. ERROR","unrecognized"})
    void onlyExplicitCleanVerdictPublishes(String reply) throws Exception {
        byte[] file="safe test text".getBytes(StandardCharsets.UTF_8);
        try (var server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
             var worker=Executors.newVirtualThreadPerTaskExecutor()) {
            var protocol=worker.submit(()->{
                try (var connection=server.accept()) {
                    connection.setSoTimeout(5000);
                    var input=new DataInputStream(connection.getInputStream());
                    assertThat(new String(input.readNBytes(10),StandardCharsets.US_ASCII)).isEqualTo("zINSTREAM\0");
                    assertThat(input.readNBytes(input.readInt())).isEqualTo(file);
                    assertThat(input.readInt()).isZero();
                    connection.getOutputStream().write((reply+"\0").getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            var scanner=new ClamScanner(server.getInetAddress().getHostAddress(),server.getLocalPort());
            try {
                var upload=new MockMultipartFile("file","notes.txt","text/plain",file);
                if(reply.equals("stream: OK")) scanner.scan(upload);
                else assertThatThrownBy(()->scanner.scan(upload)).isInstanceOfSatisfying(BizException.class,
                        ex->assertThat(ex.getErrorCode()).isEqualTo(reply.endsWith(" FOUND")?SessionErrorCode.INFECTED:SessionErrorCode.FILE_UNAVAILABLE));
                protocol.get(5,TimeUnit.SECONDS);
            } finally { scanner.close(); }
        }
    }
}
