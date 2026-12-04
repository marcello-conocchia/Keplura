package com.keplura.server.bridge;

/** Standalone entry points without the Spring configuration or the main server's environment. */
public final class BridgeMain {
    private BridgeMain() { }

    public static boolean mode(String argument) {
        return "--mcp-stdio-bridge".equals(argument) || "--mcp-stdio-worker-service".equals(argument)
                || "--mcp-relay-forwarder".equals(argument) || "--terminal-service".equals(argument);
    }

    public static int run(String mode) {
        boolean worker = !"--mcp-stdio-bridge".equals(mode);
        try {
            if ("--terminal-service".equals(mode)) TerminalService.run(System.getenv());
            else if ("--mcp-relay-forwarder".equals(mode)) RelayForwarder.run();
            else if (worker) WorkerService.run(System.getenv());
            else StdioBridge.run(System.getenv());
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (Exception e) {
            System.err.println("--terminal-service".equals(mode) ? "terminal service refused startup or stopped"
                    : worker ? "stdio worker service refused startup or stopped" : "stdio bridge refused startup or stopped");
            return 1;
        }
    }
}
