# VelocityNetworkUtilities

Chat, vanish, moderation, votes and player info for a Velocity network.

> Built for my own server with Claude Opus 5.5. Use at your own risk.

## Plugins

| Plugin | Platform | Description |
|---|---|---|
| VelocityNetworkUtilities | Proxy | Shared database and messaging, required by all proxy plugins |
| PlayerUUIDCacheVelocity | Proxy | Player name and UUID cache |
| VelocityNetworkChat | Proxy | Chat channels, mentions, private messages, item showcase |
| VelocityNetworkVanish | Proxy | Network-wide vanish |
| VelocityNetworkModeration | Proxy | Bans, mutes, kicks, warnings and chat filter |
| VelocityNetworkPlayerInfo | Proxy | Join and leave messages, player lookup |
| VelocityNetworkVotes | Proxy | Receives votes, with streaks, vote parties and rewards |
| PaperNetworkChat | Paper | Backend part of the chat |
| PaperNetworkVanish | Paper | Backend part of vanish |
| PaperNetworkVotes | Paper | Pays vote rewards, offers placeholders |

Install the Paper plugins on every backend, and always update the proxy and all backends together.

## Requirements

| Software | Version |
|---|---|
| Java | 25 |
| Proxy | [Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD) (recommended) or Velocity 4.4+ |
| Backend | Paper 26.4.1 |
| Database | PostgreSQL (recommended), MariaDB, MySQL or SQLite |
| Valkey or Redis | Optional, only useful with more than one proxy |
| [SignedVelocity](https://github.com/4drian3d/SignedVelocity) | On the proxy and every backend |
| [PAPIProxyBridge](https://github.com/WiIIiam278/PAPIProxyBridge) | Optional, for PlaceholderAPI placeholders in chat |
| [LuckPerms](https://luckperms.net) | Optional, for ranks in chat |
| [PlaceholderAPI](https://placeholderapi.com) | Optional on the backends, for vote placeholders |

## Configuration

Each plugin has a `config.yml` for settings and a `languages/` folder for messages (English and German). The chat filter words are in `filter.yml`.

The config of VelocityNetworkUtilities also holds the database, how to move to another one without losing data, and `servers`, which switches features off on single servers such as a minigame.

For votes, open port 8192 on the proxy and give the vote sites the key or token from the `keys/` folder of VelocityNetworkVotes. Rewards are set in PaperNetworkVotes.

## More

- [Commands and permissions](commands.md)
- [Building](building.md)
- [Updating to a new Minecraft version](updating.md)
