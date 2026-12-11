# Hunger Game

A last-player-standing minigame for [Paper](https://papermc.io/downloads/paper). Java players ready up in chat; Bedrock players using Geyser and Floodgate get a native Ready button. No dashboard or bot software is required.

**Use a dedicated game world and back it up first. Starting a countdown permanently clears contestants’ inventories, including armor and offhand.**

## Install

This branch contains 1.3.14. Build it using the instructions below, or download the previous packaged release (1.3.9).

1. Stop the server. Use Paper 26.3 build 273 with Java 25 for the verified build target.
2. Copy the built `build/HungerGame.jar` or download the [1.3.9 HungerGame.jar](https://github.com/oscarqht/hunger-game/releases/download/v1.3.9/HungerGame.jar) into `plugins/`. Replace any previous copy, including a JAR named `MinecraftAILastPlayerStanding.jar`; do not install both. For Bedrock, configure [Geyser and Floodgate](https://geysermc.org/wiki/) on the server. Java-only servers do not need them.
3. In the working directory where you start Paper (normally beside `server.properties`), opt in the primary world. Replace `world` below with the exact primary world name, normally `level-name` from `server.properties`. **Do not add a trailing newline.**

   ```sh
   printf '%s' 'world' > .mcai-last-player-standing
   ```

4. Start Paper. Join the selected world with two Survival or Adventure players. Use `/hungergame ready` or click **Ready**. `/hungergame` reopens the prompt, `/hungergame unready` withdraws readiness before the roster locks, and `/laststand` is an alias. If the marker is missing or does not match the primary world, the game stays inactive. The marker selects a world by name: remove or update it before replacing the save.

## Round rules (1.3.14)

- The lobby has PvP off. All eligible players must ready up. A five-second countdown moves contestants to randomized safe starts near spawn, inside the world border and opening fire ring. The plugin spreads players out and avoids repeating each player’s last starting column. If there aren't enough safe starts, the lobby reopens without clearing gear.
- Temporary loot chests open at **Go!** with randomized weapons, armor, and food. The plugin rerolls the loot each round and removes the marked chests when the round ends or the countdown is cancelled.
- At **Go!**, contestants return to full health and hunger, the world clock resets to noon, and PvP switches on. Eliminated players and late joiners spectate; leaving a live round counts as a forfeit.
- At **Go!**, a fire ring starts at a radius of 150 blocks around X=0, Z=0 and shrinks by one block every 10 seconds by default. Java players see native animated fire; Floodgate Bedrock players see flame particles. Flames appear over land, water, and in caves without changing blocks. Contestants outside the ring take one heart of zone damage per second; spectators are unaffected. If multiple contestants remain when the ring closes (25:00 by default), the round ends in a draw.
- At round end or countdown cancellation, the plugin rolls back tracked block changes in the opening arena before the lobby reopens. This does not restore inventories, containers’ contents, or the whole save. A crash or force-kill can leave changes behind.
- The last survivor wins. The lobby resets, PvP turns off, and everyone must ready up again. A server restart ends the current round.

### Optional fire ring settings

Create `.mcai-hunger-game-settings.properties` inside the selected world folder (not beside `server.properties`). Use exactly these three lines, in order, with LF line endings:

```properties
schemaVersion=1
radius=150
secondsPerBlock=10
```

The radius must be 1–150 blocks, the interval must be a positive whole number of seconds, and their product must not exceed 1,500 seconds. The plugin reads the file at the start of each countdown, so edits apply to the next round without restarting. Missing or invalid settings use the defaults shown above.

### Optional camera and bots

`MCAI_Cam` and `MCAI_Camera` are reserved spectator camera names. For another camera name or to exclude bots, create `.mcai-last-player-standing-roster` beside the world marker. Put the camera account on line one and, optionally, a path to a bot roster on line two. Relative paths are resolved from the server working directory. A roster such as `[{"name":"ExampleBot"}]` is enough. Omit the roster file setting for a human-only game; if you configure a roster, it must be readable at startup and before rounds.

## Build and test

Put JDK 25’s `java`, `javac` and `jar` on `PATH`. Start a disposable Paper 26.3 build 273 server once to populate its `libraries/` tree. Download the [Floodgate Spigot JAR](https://geysermc.org/download?project=floodgate) (2.2.x; verified with 2.2.5 build 141). Floodgate is needed to compile and test the Bedrock forms but is not bundled in the plugin.

```sh
sh build.sh /path/to/paper/libraries /path/to/floodgate-spigot.jar
```

The script compiles the plugin, runs `BedrockFormsTest` and `FireRingTest` with assertions enabled, and writes `build/HungerGame.jar`. No Minecraft world, server credentials or third-party JARs are stored in this repository.
