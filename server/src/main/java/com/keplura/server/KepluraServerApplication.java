package com.keplura.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class KepluraServerApplication {

    public static void main(String[] args) {
        if (args.length == 1 && com.keplura.server.bridge.BridgeMain.mode(args[0])) {
            System.exit(com.keplura.server.bridge.BridgeMain.run(args[0]));
        }
        SpringApplication.run(KepluraServerApplication.class, args);
    }
}
