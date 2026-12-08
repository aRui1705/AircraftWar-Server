package edu.hitsz.server;

import java.io.IOException;

/** 保存一局的玩家比分和结束状态，管理开局、计分和结算。 */
final class MatchRoom {
    private static final class Participant {
        private final PlayerConnection connection;
        private int score;
        private boolean finished;

        private Participant(PlayerConnection connection) {
            this.connection = connection;
        }
    }

    private final Participant first;
    private final Participant second;
    private boolean closed;

    MatchRoom(PlayerConnection first, PlayerConnection second) {
        this.first = new Participant(first);
        this.second = new Participant(second);
    }

    /** 开局通知发完后，才开始处理双方的比分消息。 */
    synchronized void start() throws IOException {
        first.connection.attachTo(this);
        second.connection.attachTo(this);
        String message = "START:" + first.connection.difficulty();
        first.connection.send(message);
        second.connection.send(message);
        System.out.println("Match started");
    }

    /** 记录本局有效分数，在双方都结束时结算。 */
    synchronized void receive(PlayerConnection connection, String line) throws IOException {
        Participant player = connection == first.connection ? first : second;
        if (closed) {
            return;
        }
        Participant opponent = player == first ? second : first;
        if ("QUIT".equals(line)) {
            try {
                opponent.connection.send("QUIT");
            } finally {
                disconnect();
            }
            return;
        }
        if (player.finished) {
            return;
        }

        boolean end = line.startsWith("END:");
        if (!end && !line.startsWith("SCORE:")) {
            return;
        }
        int score;
        try {
            /** 取 END:XXX 或 SCORE:XXX */
            score = Integer.parseInt(line.substring(end ? 4 : 6));
        } catch (NumberFormatException e) {
            return;
        }
        if (score < player.score) {
            return;
        }

        player.score = score;
        player.finished = end;
        if (first.finished && second.finished) {
            sendResult();
        } else {
            opponent.connection.send("SCORE:" + score);
            if (end) {
                // 只有结束时对手仍在比赛的玩家需要显示等待提示。
                player.connection.send("WAIT_RESULT");
            }
        }
    }

    private void sendResult() throws IOException {
        try {
            first.connection.send("RESULT:" + first.score + ":" + second.score);
            second.connection.send("RESULT:" + second.score + ":" + first.score);
            System.out.println("Match finished");
        } finally {
            disconnect();
        }
    }

    /** 关闭双方的连接，允许双方的读取线程重复通知断开。 */
    synchronized void disconnect() {
        if (closed) {
            return;
        }
        closed = true;
        first.connection.disconnect();
        second.connection.disconnect();
    }
}
