package edu.hitsz.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** 监听 TCP 端口，读取客户端请求并交给匹配队列或对局。 */
public class MatchServer {
    static final String LOOPBACK_ADDRESS = "127.0.0.1";
    private static final int DEFAULT_PORT = 8888;
    private static final int JOIN_TIMEOUT_MS = 5000;

    public static void main(String[] args) throws IOException {
        String bindAddress = args.length > 1 ? args[1] : LOOPBACK_ADDRESS;
        listen(portFromArgs(args), bindAddress, args.length > 2 && "--lan-http-accounts".equals(args[2]));
    }

    static int portFromArgs(String[] args) {
        return args.length == 0 ? DEFAULT_PORT : Integer.parseInt(args[0]);
    }

    /** 在指定地址和端口监听，匹配规则与连接来源无关。 */
    static void listen(int port, String bindAddress, boolean lanHttpAccounts) throws IOException {
        Matchmaker matchmaker = new Matchmaker();
        RankHttpServer.start(lanHttpAccounts);
        try (ServerSocket server = new ServerSocket(
                port, 2, InetAddress.getByName(bindAddress))) {
            System.out.println("Match server listening on " + server.getLocalSocketAddress());
            while (true) {
                Socket socket = server.accept();
                new Thread(() -> handleClient(socket, matchmaker), "match-player").start();
            }
        }
    }

    /** 等待 JOIN，加入匹配后逐行读取消息，最后释放连接和匹配状态。 */
    private static void handleClient(Socket socket, Matchmaker matchmaker) {
        PlayerConnection player = null;
        try (Socket connection = socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(
                     connection.getInputStream(), StandardCharsets.UTF_8))) {
            connection.setSoTimeout(JOIN_TIMEOUT_MS);
            String difficulty = readDifficulty(reader);
            if (difficulty == null) {
                return;
            }
            connection.setSoTimeout(0);

            player = new PlayerConnection(connection, difficulty);
            matchmaker.join(player);
            String line;
            while ((line = reader.readLine()) != null) {
                MatchRoom room = player.room();
                if (room != null) {
                    room.receive(player, line);
                }
            }
        } catch (IOException e) {
            if (player == null) {
                System.out.println("Connection ended: " + e.getMessage());
            }
        } finally {
            if (player != null) {
                matchmaker.leave(player);
            }
        }
    }

    /** 验证第一行的加入请求，提取客户端选择的难度。 */
    private static String readDifficulty(BufferedReader reader) throws IOException {
        String join = reader.readLine();
        if (join == null || !join.startsWith("JOIN:")) {
            return null;
        }
        String difficulty = join.substring("JOIN:".length());
        if ("简单".equals(difficulty) || "普通".equals(difficulty) || "困难".equals(difficulty)) {
            return difficulty;
        }
        return null;
    }
}
