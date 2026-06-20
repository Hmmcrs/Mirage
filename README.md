# Mirage

Visual anti-ESP plugin for Paper 1.21.11 that selectively masks configured underground blocks and entities per player.

## Scope

This plugin changes what a normal client renders after chunks and updates are delivered. It is not a replacement for packet time chunk obfuscation and must not be treated as an unbypassable anti-xray system.

## Installation

1. Download the Mirage JAR from the [latest release](../../releases/latest).
2. Place it in the server's `plugins` directory.
3. Start the server once to generate the default config.
4. Edit `plugins/Mirage/config.yml`, then restart the server or run `/mirage reload`.

## Building from source

Only needed when modifying the project.

- JDK 21
- Maven 3.9+

```powershell
mvn clean package
```

Maven writes the built JAR to `target/`.

## Configuration

The generated server configuration controls enabled worlds, exact material/entity names, wildcard patterns, and refresh limits. The source default is at `src/main/resources/config.yml`.

`*` matches any part of a material or entity type name. For example, `*_SHULKER_BOX` covers every shulker-box colour and `*_BOAT` covers every boat variant. Invalid names and patterns that match nothing are logged during startup.

## Commands

- `/mirage reload` — reload the configuration.
- `/mirage stats` — show masking statistics.
- `/mirage stats reset` — reset masking statistics.

All commands require `mirage.admin` (operators have it by default).
