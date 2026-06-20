# Mirage

Anti-ESP plugin for Paper 1.21.11+ that hides configured underground blocks and entities from players.

## Scope

Mirage changes what clients see after chunk and block updates are sent. It is **not** a replacement for packet-time chunk obfuscation and should not be treated as an unbypassable anti-xray system.

## Installation

1. Download the Mirage JAR from the [latest release](../../releases/latest).
2. Place it in the server's `plugins` directory.
3. Start the server once to generate the default config.
4. Edit `plugins/Mirage/config.yml`, then restart the server or run `/mirage reload`.

## Building from source

Only needed if you're modifying the project.

* JDK 21
* Maven 3.9+

```powershell
mvn clean package
```

The built JAR will be written to `target/`.

## Configuration

Mirage generates a configuration file on first startup. From there you can choose which worlds are affected, which materials and entities are hidden, which wildcard patterns are used, and refresh limits.

The default configuration can be found at `src/main/resources/config.yml`.

`*` matches any part of a material or entity type name. For example, `*_SHULKER_BOX` matches all shulker box variants, while `*_BOAT` matches all boat variants.

Mirage will warn you during startup if a name is invalid or a pattern doesn't match anything.

## Commands

* `/mirage reload` — reload the configuration.
* `/mirage stats` — show masking statistics.
* `/mirage stats reset` — reset masking statistics.

All commands require `mirage.admin` (operators have it by default).
