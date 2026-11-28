# ProxyPass

A proxy for Minecraft: Bedrock Edition that shows and logs every packet between a client and a server.

## Run

Install Java 25, download `ProxyPass.jar` from [GitHub Releases](https://github.com/CloudburstMC/ProxyPass/releases), and run it in the folder where you want its files:

```
java -jar ProxyPass.jar
```

Add `nogui` for the command line instead of the window.

Set the server to proxy, start the proxy, then add this machine's address with port 19122 as a server in Minecraft.

## Accounts

By default ProxyPass joins the server with your Xbox account, asking you to sign in the first time. Offline joins as the connecting player, unauthenticated.

Keep `auth.json` private: it holds your sign-in tokens.

## Settings

Settings are in `config.yml`.

## Captures

Each session is saved in `sessions/<player>-<time>/`, with its packets in `packets.jsonl`.

`packets.jsonl` is a header line, then one JSON object per packet:

```jsonl
{"proxypass":1,"player":"Steve","xuid":"2535400000000000","minecraftVersion":"1.26.60","protocolVersion":2225,"start":"2026-11-28T01:00:00Z"}
{"time":"2026-11-28T01:00:01.250Z","direction":"client_bound","id":9,"name":"TextPacket","blocked":false,"bytes":"CQ==","packet":{"type":"CHAT","sourceName":"Steve","message":"Hi"}}
```

## Build

With JDK 25, from the project root:

| Task                             | Command                      |
| -------------------------------- | ---------------------------- |
| Build `build/libs/ProxyPass.jar` | `./gradlew shadowJar`        |
| Run the window                   | `./gradlew run`              |
| Run the command line             | `./gradlew run --args=nogui` |
| Run the tests                    | `./gradlew test`             |

On Windows, use `.\gradlew.bat`. Running from source keeps its files in `run/`.
