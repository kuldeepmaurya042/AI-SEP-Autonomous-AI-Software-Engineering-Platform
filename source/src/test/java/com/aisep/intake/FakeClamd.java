package com.aisep.intake;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A minimal stand-in for {@code clamd} that speaks the documented PING and INSTREAM protocol (command,
 * 4-byte big-endian chunk lengths, zero-length terminator, one reply line). It reports the EICAR
 * test string as infected. A real ClamAV daemon is not available in the build workspace.
 */
public final class FakeClamd implements AutoCloseable {

    static final String EICAR = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";

    private final ServerSocket server;
    private final Thread thread;
    final AtomicInteger scans = new AtomicInteger();

    public FakeClamd() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        thread = Thread.ofVirtual().start(this::serve);
    }

    public int port() {
        return server.getLocalPort();
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                ByteArrayOutputStream command = new ByteArrayOutputStream();
                for (int b = in.read(); b > 0; b = in.read()) {
                    command.write(b);
                }
                if (command.toString(StandardCharsets.US_ASCII).equals("zPING")) {
                    s.getOutputStream().write("PONG\0".getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().flush();
                    continue;
                }
                if (!command.toString(StandardCharsets.US_ASCII).equals("zINSTREAM")) {
                    continue;
                }
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                for (int len = in.readInt(); len > 0; len = in.readInt()) {
                    data.write(in.readNBytes(len));
                }
                scans.incrementAndGet();
                String reply = data.toString(StandardCharsets.ISO_8859_1).contains(EICAR)
                        ? "stream: Eicar-Test-Signature FOUND" : "stream: OK";
                OutputStream out = s.getOutputStream();
                out.write((reply + "\0").getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } catch (IOException e) {
                // closed or a broken client; keep serving
            }
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        thread.interrupt();
    }
}
