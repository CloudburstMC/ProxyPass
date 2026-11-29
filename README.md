# ProxyPass

ProxyPass sits between a Minecraft: Bedrock Edition client and server. You can watch packets as you play, inspect their fields and raw bytes, and open a saved capture later.

## Getting started

Install Java 25, download `ProxyPass.jar` from [GitHub Releases](https://github.com/CloudburstMC/ProxyPass/releases), and run it from the folder where you want ProxyPass to save its settings and captures.

```sh
java -jar ProxyPass.jar
```

1. Enter the destination server’s address and port under **Server**.
2. Choose **RakNet** or **NetherNet** to match the destination server.
3. Use **Sign in…** if the server requires Xbox authentication. For a server that accepts unauthenticated players, choose **Offline (no account)**.
4. Click **Start**, then connect from Minecraft using the address of the computer running ProxyPass. The default listen port is `19122`. If you’re on another device on the same network, use the proxy computer’s LAN address.

ProxyPass saves its settings in `config.yml`. Keep `auth.json` private if you save an account. It contains sign-in tokens.

## Looking through a capture

Select a session, then select a packet. The **Fields** tab shows the decoded values, and **Hex** shows the captured bytes. Use the search box to find a packet by name, or narrow the list by direction, stage, or packet type.

When you’re tracing a change, **Next related** moves between the received packet and any matching outbound records in the current view. **Received** is what arrived at ProxyPass. **Encoded** is what ProxyPass prepared to send.

File logging writes `packets.jsonl` to the session folder under `sessions/`. To revisit a capture, click **Open capture…** and select that file.

## Running from a terminal

Set the destination and transport in `config.yml`, then run:

```sh
java -jar ProxyPass.jar nogui
```

For packet output in the terminal, set `packets.log` to `console` or `both`. The `both` setting also keeps a capture file.

## Building from source

Use JDK 25 and run these commands from the project root. On Windows, use `.\gradlew.bat` in place of `./gradlew`.

| Command               | Result                           |
| --------------------- | -------------------------------- |
| `./gradlew run`       | Start ProxyPass from source      |
| `./gradlew test`      | Run the test suite               |
| `./gradlew shadowJar` | Build `build/libs/ProxyPass.jar` |
