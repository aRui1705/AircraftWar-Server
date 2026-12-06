package edu.hitsz.server;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** 保存一个已加入匹配的客户端连接，并负责向它发送消息。 */
final class PlayerConnection {
    private final Socket socket;
    private final BufferedWriter writer;
    private final String difficulty;
    private volatile MatchRoom room;

    PlayerConnection(Socket socket, String difficulty) throws IOException {
        this.socket = socket;
        this.difficulty = difficulty;
        writer = new BufferedWriter(new OutputStreamWriter(
                socket.getOutputStream(), StandardCharsets.UTF_8));
    }

    String difficulty() {
        return difficulty;
    }

    MatchRoom room() {
        return room;
    }

    void attachTo(MatchRoom room) {
        this.room = room;
    }

    boolean isClosed() {
        return socket.isClosed();
    }

    /** 使用换行分隔消息，并立即刷新输出。 */
    void send(String message) throws IOException {
        writer.write(message);
        writer.newLine();
        writer.flush();
    }

    /** 关闭连接并唤醒正在等待数据的读取线程。 */
    void disconnect() {
        try {
            socket.close();
        } catch (IOException e) {
            System.out.println("Close failed: " + e.getMessage());
        }
    }
}
