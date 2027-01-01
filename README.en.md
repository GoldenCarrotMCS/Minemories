# Minemories

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

[简体中文](README.md) | **English** | [Español](README.es.md)

[![CI](https://github.com/Becerritoo/Minemories/actions/workflows/ci.yml/badge.svg)](https://github.com/Becerritoo/Minemories/actions/workflows/ci.yml)
[![GitHub release](https://img.shields.io/github/v/release/Becerritoo/Minemories)](https://github.com/Becerritoo/Minemories/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

**Capture your adventures. Share your memories.**

Minemories adds craftable digital cameras, collectible Instax-style map photographs, murals, client-side photo editing, and optional Discord sharing to Minecraft.

Paper works on its own with a server-side scene renderer. The optional Fabric, Forge, and NeoForge client mods capture the player's actual view and add previews, captions, local copies, and the Instax editor.

Current compatibility: **Minecraft Java 26.3**, Paper, Fabric, Forge, NeoForge, and Java 25.

## Highlights

- Craft MIRA digital cameras, charge the battery, replace the memory card and repair the body in an anvil.
- Produce persistent 1×1 Instax maps that can be renamed, traded, duplicated, and framed.
- Enlarge client-rendered photographs into continuous 2×2, 3×3, or 4×4 murals.
- Capture and edit the real client view with Fabric, Forge, or NeoForge.
- Let unmodded and compatible Bedrock players use Paper's bounded scene renderer.
- Share through a protected server destination, DiscordSRV, or personal webhooks.
- Transfer server-managed photos through the existing Minecraft connection without another port.
- Validate sizes, sessions, images, cooldowns, permissions, and signed camera state on Paper.

## Downloads

- [Hangar](https://hangar.papermc.io/Becerritoo/Minemories) — Paper plugin.
- [Modrinth](https://modrinth.com/project/minemories) — Fabric, Forge, NeoForge, and Paper.
- [GitHub Releases](https://github.com/Becerritoo/Minemories/releases) — every artifact, resource pack, and SHA-256 checksums.

Install `minemories-paper-<version>.jar` in the server's `plugins/` directory. Players who want real-view capture install the JAR matching their loader in `mods/`; Fabric also requires Fabric API.

## Quick start

### Server owners

1. Install the Paper JAR and restart the server.
2. Configure DiscordSRV or a fallback webhook in `plugins/Minemories/config.yml`.
3. Run `/minemories reload` and `/minemories status`.
4. Publish the included resource pack for clients without a Minemories mod.

### Players

1. Craft a camera and hold it in your main hand.
2. In the Java mod, drag to aim, tap to focus and press Enter to shoot. Without the mod, hold and release right-click.
3. Review and print, or save locally. The Java mod defaults to RAW+PNG. Linear DNG stays on your device.
4. Keep the Instax, place it in a frame, or enlarge it in a cartography table.

## Documentation

Start with the [documentation index](docs/README.en.md), or open the [complete user and administrator guide](docs/GUIDE.en.md).

- [Installation and configuration](docs/GUIDE.en.md#installation)
- [Player experience, Instax prints, and murals](docs/GUIDE.en.md#player-experience)
- [DiscordSRV and AuthMe](docs/GUIDE.en.md#discordsrv-and-authme)
- [Commands and permissions](docs/GUIDE.en.md#commands-and-permissions)
- [Security and threat model](docs/SECURITY.en.md)
- [Binary protocol](docs/PROTOCOL.en.md)
- [Versioning policy](VERSIONING.md)
- [Contributing](CONTRIBUTING.md)

## Building

This fork uses [GitHub Actions CI](https://github.com/GoldenCarrotMCS/Minemories/actions/workflows/ci.yml) exclusively for builds, automated tests and packaging. Download `minemories-<commit SHA>` under **Artifacts**. Do not build locally.

Minemories is MIT licensed and developed by Becerritoo.
