package edu.hitsz.server;

import java.io.IOException;

/** Android Studio 的本机联机入口，同时启动服务器和模拟器端口转发。 */
public final class EmulatorMatchServer {
    public static void main(String[] args) throws IOException {
        int port = MatchServer.portFromArgs(args);
        Thread[] forwardings = new Thread[2];
        int[] ports = {port, RankHttpServer.PORT};
        for (int i = 0; i < ports.length; i++) {
            forwardings[i] = new Thread(
                    new EmulatorPortForwarder(ports[i]),
                    "emulator-port-forwarding-" + ports[i]);
            forwardings[i].setDaemon(true);
            forwardings[i].start();
        }
        try {
            MatchServer.listen(port, MatchServer.LOOPBACK_ADDRESS, true);
        } finally {
            for (Thread forwarding : forwardings) {
                forwarding.interrupt();
            }
        }
    }

    private EmulatorMatchServer() {
    }
}
