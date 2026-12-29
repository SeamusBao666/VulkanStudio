# Release history

This file provides a human-readable timeline for the public `main` branch. Detailed verification notes and platform-specific build instructions are in [README.md](README.md).

## 0.18.0-preview

- Renamed the app to VicoFun while preserving its Android application ID and existing projects.
- Enabled authorized cross-project workflows with draft recovery and checks against stale operations.
- Removed task limits from the built-in Agent, MCP and AppFunctions. Previous task limits no longer apply. Usage reporting, cancellation and revocation remain available.

- Added public PICO Spatial Pack SDK examples, editable project skills and Markdown project documents.
- Added bilingual Android UI, reorderable project libraries, saved-project shortcuts and on-demand capture permissions.
- Added runtime file I/O, SAF transfers, native media validation and generated glTF preview improvements.
- Public `main` now has a reproducible vendored toolchain package set, cross-platform host scripts, a root license/notice and GitHub Actions validation.

## 0.17.x

- Added group provider settings, refreshed model catalogs, per-provider task limits, shared viewport/presentation details and saved-project search.
- Added Mac/Linux-friendly host build details and clearer device tests.
- 0.17.1 public snapshot documented 34 examples and MCP/AppFunctions entry points.

## 0.16.x

- Added the compact mobile toolbar, Agent/chat controls, step approvals, MCP sessions, device linking and share-import improvements.
- Hardened workspace switching and upgrade preservation checks.

## 0.15.x

- Added built-in AI flows, project exchange, native MCP and Android AppFunctions.
- Improved on-device C++17/Vulkan/OpenXR development and symptom reporting.

## 0.12.0

- Added native AAudio, audio asset preview/replacement and editable sound source in the 10 audio examples.
- Added GLB starship, large resource handling and OpenXR orientation improvements.

## Earlier previews

The first public snapshots focused on a single-device loop: edit C++17, compile with bundled Clang/LLD, run Vulkan/OpenXR/AAudio and inspect the result without a host build environment.
