<div align="center">

<img src="https://img.shields.io/badge/Platform-Android%209%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white"/>
<img src="https://img.shields.io/badge/Architecture-Multi--Arch-FF6B35?style=for-the-badge"/>
<img src="https://img.shields.io/badge/License-MIT-green?style=for-the-badge"/>
<img src="https://img.shields.io/badge/Status-Alpha-orange?style=for-the-badge"/>
<img src="https://img.shields.io/badge/Version-2.0.0-blue?style=for-the-badge"/>
<img src="https://img.shields.io/github/stars/Zohaib8090/KodrixIDE?style=for-the-badge&color=blue"/>

<br/>
<br/>

# Kodrix

### A fully standalone, native IDE for Android. No PC. No Termux. No compromises.

**Code from anywhere. Build for everywhere.**

*Built by [@Zohaib8090](https://github.com/Zohaib8090) — 17 years old, Karachi, Pakistan*

[Website](https://kodrixide.duckdns.org) · [Download APK](https://github.com/Zohaib8090/KodrixIDE/releases) · [Report Bug](https://github.com/Zohaib8090/KodrixIDE/issues) · [Request Feature](https://github.com/Zohaib8090/KodrixIDE/discussions)

</div>

---

## What is Kodrix?

Kodrix is a **complete, professional development environment** that runs entirely on your Android phone. Unlike other mobile code editors, it doesn't require Termux, a remote server, or a PC. Everything runs natively on-device.

Clone a repo, install npm packages, run Python scripts, compile C files, ask an AI agent, run a dev server and preview it — all from your phone.

> This is not a toy editor. This is a full IDE.

---

## Installation

1. Download the latest APK from [Releases](https://github.com/Zohaib8090/KodrixIDE/releases). Most phones need the `arm64-v8a` one
2. On your Android phone, go to **Settings → Security → Install unknown apps** and allow your file manager
3. Open the downloaded APK and tap **Install**
4. Open Kodrix and start coding

> **Minimum requirements:** Android 9+ (API 28) · Universal Architecture Support · ~500MB free storage · 4GB RAM recommended

---

## Features

### Editor
- **Autocomplete and errors** through real language servers, next to the cursor, with a Problems tab for every open file
- **Tabs and split view**, undo and redo, and unsaved text that survives Android stopping the app
- **Colours** for over 20 languages
- **Symbol keys** above the keyboard
- **Search** through the whole project

### Languages
- **Ready to use:** JavaScript, TypeScript, HTML, CSS, JSON, Shell and Git
- **One tap in the Marketplace:** Python, C and C++, Rust, Go, PHP, Lua, Zig and more, with their autocomplete. Installed languages can be paused or removed
- **3,000+ command line packages** from the Termux repositories, and npm packages for the open project

### Terminal
- **Real terminal** with full colour and cursor support, several sessions and a row of extra keys (ESC, TAB, CTRL, arrows)
- **Node.js and npm** built in

### Git & GitHub
- **Source Control panel:** clone, stage, commit, push, pull, branches and history
- **Sign in to GitHub** with a code or a personal access token, kept encrypted on the device

### Run and preview
- **Run panel** for the open file and the scripts in `package.json`
- **Built-in browser** for your dev server, with a console tab, a page inspector, a desktop mode, and camera, microphone and file access for the pages you test
- **Port sharing** through bore.pub
- **App log** with filtering

### Projects
- **Files:** create, rename, copy, move and delete, without ever replacing a file by accident
- **Import and export** projects as ZIP files

### AI coding agent
- **Does the work:** edits files, runs commands, reads the errors and fixes them. Each chat has its own permission mode (ask every time, edit automatically, bypass)
- **Your own AI account:** add an API key for OpenRouter, Anthropic, OpenAI, Google and others, or your own server's address. Keys are stored encrypted on the device

---

## Supported Frameworks & Languages

| Target | Status | Notes |
|--------|--------|-------|
| Python 3 | ✅ Working | Installed from the Marketplace, with autocomplete |
| React + Vite | ✅ Working | Use `@vitejs/plugin-react` (not swc variant) |
| Express / Node.js | ✅ Working | Full support |
| Vue + Vite | ✅ Working | Pure JS build |
| Svelte + Vite | ✅ Working | Pure JS build |
| Next.js | ✅ Working | Webpack mode, no Turbopack |
| C / C++ | ✅ Working | Installed from the Marketplace, with `clangd` |

### Languages in the Marketplace

An automatic test installs each one on an Android 14 emulator, compiles and runs a program, uses a downloaded library and looks for suggestions in the editor. A second one compiles and runs the same programs on an ARM computer, with only the system calls Android allows an app. Zig and Crystal programs run only in the second, because they don't support the emulator's processor.

| | Languages |
|---|---|
| Autocomplete, downloaded libraries included | Python, C and C++, Rust, Go, PHP, Dart |
| Autocomplete | Lua, Gleam, Swift, Zig (experimental), Markdown, TOML |
| Runs in the terminal, no autocomplete | Ruby, Java, Kotlin, Perl, Elixir, Haskell, Nim, Crystal, Deno, Bun |

JavaScript, TypeScript, HTML, CSS, JSON and Shell are built in. Crystal, Deno, Bun and Markdown support need a 64-bit phone.

---

## Architecture

```
Kodrix
├── androidApp/     Android app: activity, native code, bundled binaries (jniLibs/)
│   └── cpp/        PTY, and the shim that lets downloaded programs start on Android 10+
├── shared/         Kotlin Multiplatform + Compose
│   ├── commonMain  editor, language server client, AI agent, git, files (unit tested)
│   └── androidMain screens, terminal, language installer
└── tools/          Emulator tests and release scripts
```

Bundled for arm64-v8a, armeabi-v7a, x86 and x86_64: Node.js, git, libcurl, OpenSSL and ICU.
Languages from the Marketplace come from the Termux package repositories; the Termux app is not needed.

---

## Building from Source

> For developers who want to modify or contribute to Kodrix.

**Prerequisites:**
- Git LFS (the bundled binaries are stored with it)
- JDK 17
- Android SDK 34, NDK 30.0.14904198 and CMake 3.22.1

```bash
git clone https://github.com/Zohaib8090/KodrixIDE.git
cd KodrixIDE
./gradlew :androidApp:assembleDebug
# APKs: androidApp/build/outputs/apk/debug/

./gradlew :shared:desktopTest
```

Releases are described in [documents/RELEASING.md](documents/RELEASING.md).

---

## Roadmap

- [x] Terminal with PTY
- [x] Git clone over HTTPS
- [x] GitHub OAuth login
- [x] npm install
- [x] React + Vite support
- [x] Next.js support
- [x] Built-in browser with DevTools
- [x] Port forwarding (bore.pub)
- [x] Multi-file tabs + split screen
- [x] Source control UI
- [x] Auto update notifications
- [x] Termux terminal emulator integration
- [x] Syntax highlighting
- [x] Smart keyboard row
- [x] Run panel and app log
- [x] Installable languages with autocomplete
- [x] Multi-Architecture binary build profiles
- [x] LSP autocomplete (Python `pylsp`, JS/TS, HTML, CSS, JSON, Bash)
- [x] Integrated AI coding agent 
- [x] Native C/C++ cross-compiler toolchain (Clang 21 + clangd LSP)
- [ ] React Native support
- [ ] Flutter support

---

## Known Limitations

| Limitation | Reason | Planned Fix |
|------------|--------|-------------|
| No iOS support | Platform limitation | Not planned |
| Turbopack not supported | Needs native SWC recompile | In progress |

---

## Found a Bug?

Open an issue on GitHub with steps to reproduce.

---

## Acknowledgements

- [Termux](https://termux.dev/) — Terminal emulator library and language packages
- [Node.js](https://nodejs.org/) — JavaScript runtime
- [musl](https://musl.libc.org/) — C library used to start programs built for it
- [bore](https://github.com/ekzhang/bore) — Port forwarding
- [XZ for Java](https://tukaani.org/xz/java.html) — Pure-Java XZ decompression for Clang toolchain install

---

## License

MIT License — see [LICENSE](LICENSE) for details.

---

<div align="center">

Made with ❤️ by a 17-year-old developer from Karachi, Pakistan

If Kodrix helps you, consider [sponsoring](https://github.com/sponsors/Zohaib8090)

⭐ Star this repo if you find it useful!

</div>
