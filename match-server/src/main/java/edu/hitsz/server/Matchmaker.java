package edu.hitsz.server;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** 管理每个难度的等待位，为两名同难度玩家创建一个房间。 */
final class Matchmaker {
    private final Map<String, PlayerConnection> waitingByDifficulty = new HashMap<>();

    synchronized void join(PlayerConnection player) throws IOException {
        PlayerConnection first = waitingByDifficulty.remove(player.difficulty());
        if (first == null || first.isClosed()) {
            player.send("WAIT");
            waitingByDifficulty.put(player.difficulty(), player);
            return;
        }
        new MatchRoom(first, player).start();
    }

    /** 断线后按原连接移除，避免清除同难度的下一位玩家。 */
    void leave(PlayerConnection player) {
        synchronized (this) {
            waitingByDifficulty.remove(player.difficulty(), player);
        }
        MatchRoom room = player.room();
        if (room != null) {
            room.disconnect();
        }
    }
}
