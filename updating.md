# Updating

How to bring this project to a new Minecraft version without breaking it. Written for developers and AIs who have never seen the code.

## 1. Find out what changed

Read the news for the new version before touching anything:

- [Paper news](https://papermc.io/news) and the [Paper](https://docs.papermc.io/paper/) and [Velocity](https://docs.papermc.io/velocity/) docs
- Release notes and commits of [Paper](https://github.com/PaperMC/Paper), [Velocity](https://github.com/PaperMC/Velocity), [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD) and [Adventure](https://github.com/PaperMC/adventure)

In a clone of Velocity or Velocity-CTD, this shows what happened in the parts this project depends on:

```bash
git log --oneline v4.4.1..HEAD -- api proxy/src/main/java/com/velocitypowered/proxy/connection
```

Look for: `deprecated`, `removal`, `PlayerChatEvent`, `CommandExecuteEvent`, `LoginEvent`, `DisconnectEvent`, `PluginMessageEvent`, `ProxyPingEvent`, `TabList`, `DataComponent`, `AsyncPlayerSendSuggestionsEvent`, `signed`.

## 2. Versions

| What | Where | Newest version |
|---|---|---|
| Minecraft, Paper API, Velocity API, Velocity-CTD API | `gradle.properties` | [Paper](https://papermc.io/downloads/paper), [Velocity](https://github.com/PaperMC/Velocity/releases), [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD/releases) |
| Gradle | `gradle/wrapper/gradle-wrapper.properties` | [Gradle](https://gradle.org/releases/) |
| Shadow plugin | `build.gradle.kts` | [Shadow](https://github.com/GradleUp/shadow/releases) |
| Java | `build.gradle.kts`, `.github/workflows/build.yml` | What Paper and Velocity are built for |
| HikariCP, PostgreSQL, MariaDB, SQLite, Jedis, SnakeYAML, Adventure | `networkutilitiescommon/build.gradle.kts` | [Maven Central](https://central.sonatype.com) |
| LuckPerms, PAPIProxyBridge | `velocitynetworkchat/build.gradle.kts` and `tests/build.gradle.kts` | Their release pages |
| PlaceholderAPI | `papernetworkvotes/build.gradle.kts` and `tests/build.gradle.kts` | [Modrinth](https://modrinth.com/plugin/placeholderapi/versions), where the build takes it from |
| Test servers | `tests/docker-compose.yml` | The versions people really run |

Held back on purpose: the MariaDB driver stays on 3.5 until 4.x has proved itself. Adventure has to match the version Paper and Velocity ship.

## 3. Order

1. Create a branch named after the Minecraft version, such as `26.4.1`.
2. Run `./gradlew build` before changing anything. It has to pass, or you cannot tell later what you broke.
3. Change `gradle.properties`. Build with `./gradlew build` and `./gradlew build -Pctd`.
4. Then the libraries, a few at a time, with both builds after each.
5. Go through section 4.
6. Run the checks on all databases, see [building.md](building.md).
7. Test on a real proxy and server, see section 6.

**A push to a branch named `26.*` publishes a release at once.** Push last.

## 4. What can break although it compiles

| Part | Code | What to check |
|---|---|---|
| Joining and leaving | `PlayerConnectionListener`, `MuteListener`, `VanishListener`, `JoinLeaveListener` | Which events fire, in which order. Velocity-CTD differs: it registers a player before `LoginEvent`, reports a refused login as `PRE_SERVER_JOIN`, and with kick-existing the old connection's `DisconnectEvent` comes before the new login. Read its `PlayerRegistry.java`. |
| Signed chat | `ChatListener`, `FilterListener`, `MuteListener` | Changing or stopping a signed message disconnects the player unless SignedVelocity is on both sides. What goes on to a backend must never be changed. |
| Order of listeners | every `@Subscribe(priority = ...)` | Mutes 200, `BackendCommands` 175, filter 150, chat 100. A higher number runs first. The guards and the answers from backends run last. |
| Messages between proxy and backend | `Protocol` in chat and votes, `VanishStateListener` | Each `Protocol` exists twice and both must agree byte for byte. |
| Channel guards | `ChannelGuard`, `BackendBridge` | Without them a modified client can act as the proxy: show vanished players or pay itself rewards. |
| Vanish | `VanishManager`, `VanishListener`, `VanishStateListener` | Tab list, server list, command suggestions, entities. Every new way to list players is a new leak. |
| Item data | `ProxyRequestListener` | Item components change with almost every Minecraft version. |
| Config updates | `ConfigMigrator`, `YamlConfig.load` | Options the owner never changed move to new defaults. `database` and `messaging` are pinned, or an update would switch the database. |
| SQL | every `*Dao`, `DatabaseManager`, `OldDatabase` | Has to work on PostgreSQL, MariaDB, MySQL and SQLite. A new table needs `copyFromOldDatabase` right after it is created. |
| Votes | `VoteReceiver` | The Votifier protocol is fixed by the vote sites. The port is open to the internet, so keep every limit. |

New or changed settings go into `config.yml`, all wording into the three files under `languages/`, which need the same keys. The checks fail otherwise.

## 5. Other plugins

| Plugin | Used for | Without it |
|---|---|---|
| [SignedVelocity](https://github.com/4drian3d/SignedVelocity) | Stopping and changing chat | Players are disconnected when a message is stopped. The log says so at start. |
| LuckPerms | Permissions, ranks in chat | No ranks, `<vault_prefix>` and the others are empty |
| PAPIProxyBridge | PlaceholderAPI placeholders in chat formats | They stay as written |
| PlaceholderAPI | Vote placeholders on backends | No placeholders, rewards still work |
| HuskHomes, TAB | Nothing, but they read the `vanished` tag | |

SignedVelocity must support the new Minecraft version before you go live. If it does not, wait.

## 6. Before a release

- Both builds pass, on all databases, without warnings in the normal one.
- Every commit since the last release has been read again: bugs, security, threads, lost data.
- Every command, permission, setting and placeholder of the last version still exists.
- An update over the old configs and a copy of the real database keeps all bans, mutes and settings.
- Every bug you fixed has a check in `tests/` that fails without the fix.

Then with real players, on a test proxy with a test server:

1. Chat in every channel, `[item]`, `[inv]`, `[pos]`, rank visible.
2. Mute, then log in again: still muted. Ban, kick, IP ban.
3. Vanish: not in the server list, not in the tab list, not found by `/tpa`.
4. `/pinfo` of a banned player after they tried to join.
5. `/vote test` for an online and an offline player, and the placeholders.
6. A second server with `chat` off: its own chat works, staff chat too.

Make a backup of the worlds, configs and database, keep the old jars, and update the proxy and all backends together. A world opened by a newer Minecraft version cannot go back.
