# Changelog

## [2.0.0]

### More languages
- Install Python, C and C++, Rust, Go, PHP, Lua, Dart, Gleam, Swift and Zig (experimental) from Marketplace, together with their autocomplete. Installed languages can be paused and removed.
- Ruby, Java, Kotlin, Perl, Elixir, Haskell, Nim, Crystal, Deno and Bun run in the terminal. They have no autocomplete yet.
- Libraries work too: pip, gem, cargo, go, composer, cpan, mix, nimble, pub and npm download them, and commands they install can be typed in the terminal.
- Search and install more than 3,000 command line packages from the same place.
- JavaScript, TypeScript, HTML, CSS, JSON, Shell and Git work without installing anything.

### Editor
- Run code from the editor: the green button runs the file or what you selected, and the marks beside the line numbers run a `main` function, a `// %%` cell or a code block in a Markdown file.
- Autocomplete, errors and warnings now follow what you type, and suggestions appear next to the cursor.
- Undo and redo, a row of symbol keys above the keyboard, and colours for over 20 languages.
- Closing a file with unsaved changes asks first, and open files come back with their unsaved text after Android stops the app.
- Search goes through the whole project and opens the file at the right line.
- A Problems tab lists every error in the open files, and a tap takes you there.

### AI agent
- The agent now does the work: it reads and edits the files of your project, runs commands, sees the errors and fixes them.
- Add your own key for OpenRouter, Anthropic, OpenAI, Google and others. Keys are stored encrypted on the phone.
- You choose how much it may do without asking, and can take back its file changes. Chats are saved.
- The Gemini sign-in is gone. Google works with an API key now.

### Git and GitHub
- Clone, pull, push, branches, staging and commits work from Source Control, with git's own message when something fails.
- Sign in to GitHub with a code or with a personal access token.

### Screens
- The side panel slides over the editor instead of pushing it off a phone screen.
- New Run panel for the open file and the scripts in package.json.
- The built-in browser has a console tab, a desktop mode and a page inspector.

### Fixed
- Installing over 1.1.2 no longer breaks the terminal.
- Fast typing no longer loses or swaps letters in the editor.
- `npm run` passes on its arguments.
- Creating, renaming or pasting a file never replaces one that is already there.
- Opening a very large file no longer crashes the app.
- Secure connections are checked everywhere. Earlier versions skipped that check in git.

### Good to know
- The Extensions tab is gone. What it listed was never loaded by the app; languages and npm packages stay in Marketplace.
- Kodrix sends usage numbers, the phone model and crash reports through Firebase.
