# Building

Requires Java 25. Gradle is included through the wrapper.

```bash
./gradlew clean build
```

The finished plugins are placed in `deploy/`:

| Jar | Install on |
|---|---|
| `VelocityNetworkUtilities-<version>-all.jar` | Proxy |
| `PlayerUUIDCacheVelocity-<version>-all.jar` | Proxy |
| `VelocityNetworkChat-<version>-all.jar` | Proxy |
| `VelocityNetworkVanish-<version>-all.jar` | Proxy |
| `VelocityNetworkModeration-<version>-all.jar` | Proxy |
| `VelocityNetworkPlayerInfo-<version>-all.jar` | Proxy |
| `VelocityNetworkVotes-<version>-all.jar` | Proxy |
| `PaperNetworkChat-<version>-all.jar` | Every Paper backend |
| `PaperNetworkVanish-<version>-all.jar` | Every Paper backend |
| `PaperNetworkVotes-<version>-all.jar` | Every Paper backend |

The version is the Minecraft version and the build number, or `dev` for a build on your own PC.

## Tests

Every build also runs the checks in `tests/`, on SQLite. To run them on real servers as well, which CI always does, start Docker and then:

```bash
docker compose -f tests/docker-compose.yml up -d --wait
TEST_SERVERS=all ./gradlew build
```

`./gradlew :tests:checks -Ponly=Vote` runs only the checks with that in their name.

## Velocity-CTD

```bash
./gradlew clean build -Pctd
```

The `-Pctd` flag builds against the [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD) API instead of Velocity's. The resulting jars are the same either way and run on both proxies, so the flag is only a compatibility check: the build fails if the plugins use anything Velocity-CTD does not have. CI runs this check on every build.

## Versions

The versions that change with Minecraft are set in `gradle.properties`:

| Property | Description |
|---|---|
| `minecraftVersion` | Minecraft version, also used as the `api-version` of the Paper plugins |
| `paperApiVersion` | Paper API |
| `velocityApiVersion` | Velocity API |
| `ctdApiVersion` | Velocity-CTD API, used with `-Pctd` |

How to update to a new Minecraft version is described in [updating.md](updating.md).

## Releases

Every push to a version branch is built by GitHub Actions and released as **VelocityNetworkUtilities (version)** with all jars attached. Changes to documentation only are not built.
