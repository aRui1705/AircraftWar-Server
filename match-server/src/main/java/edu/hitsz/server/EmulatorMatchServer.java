package edu.hitsz.server;

import java.io.IOException;

/** Android Studio 的本机联机入口，同时启动服务器和模拟器端口转发。 */
public final class EmulatorMatchServer {
    public static void main(String[] args) throws IOException {
        int port = MatchServer.portFromArgs(args);
        Thread forwarding = new Thread(
                new EmulatorPortForwarder(port), "emulator-port-forwarding");
        forwarding.setDaemon(true);
        forwarding.start();
        try {
            MatchServer.listen(port, MatchServer.LOOPBACK_ADDRESS);
        } finally {
            forwarding.interrupt();
        }
    }

    private EmulatorMatchServer() {
    }
}
