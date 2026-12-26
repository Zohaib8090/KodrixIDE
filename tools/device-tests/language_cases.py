"""What is checked for each language in Marketplace. One entry per tool id.

files     the project, by path. `pack` first runs a package manager in the project folder.
run       (command, text its output must hold), as Kodrix's own Run button starts it
library   the same for a program that uses a downloaded library
commands  (command, text): a program that a package manager installed, by its own name
files_from_web  downloads to put in the project first
more      files written after the programs ran: half-typed ones would break the build
suggest   (file, suggestion): the editor must offer it at the end of that file
"""

GSON = {"gson-2.11.0.jar": "https://repo1.maven.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.jar"}

CASES = {
    "web": {  # nothing to install from Marketplace
        "files": {
            "main.js": "const a = [1, 2, 3];\nconsole.log('sum', a.reduce((x, y) => x + y));\n",
            "main.ts": "type P = { n: number };\nconst p: P = { n: 42 };\nconsole.log('typed', p.n);\n",
            "main.sh": "for i in 1 2 3; do printf \"$i\"; done; echo\n",
            "lib.js": "const dayjs = require('dayjs');\nconsole.log('year', dayjs('2020-02-03').year());\n",
            "s1.js": "const list = [1, 2];\nlist.redu",
            "s2.js": "const dayjs = require('dayjs');\ndayjs().startO",
            "s3.ts": "const word: string = 'a';\nword.toUpperC",
            "s4.html": "<!doctype html>\n<html>\n<body>\n<sect",
            "s5.css": "body {\n  backgro",
            "s6.sh": "ech",
            "package.json": "{\n  \"name\": \"web\",\n  \"version\": \"1.0.0\"\n}\n",
            "tsconfig.json": "{\n  \"compilerOptions\": {\n    \"stri",
        },
        "run": [("node main.js", "sum 6"), ("node main.ts", "typed 42"), ("sh main.sh", "123")],
        "pack": "npm install dayjs",
        "commands": ("npm install -g cowsay && cowsay tool", "< tool >"),
        "library": ("node lib.js", "year 2020"),
        "suggest": [("s1.js", "reduce"), ("s2.js", "startOf"), ("s3.ts", "toUpperCase"), ("s4.html", "section"),
                    ("s5.css", "background"), ("s6.sh", "echo"), ("tsconfig.json", "strict")],
    },
    "node": {
        "files": {"main.js": "console.log('node', process.version);\n"},
        "run": [("node main.js", "node v")],
        "pack": "npm init -y >/dev/null && npm install dayjs",
        "library": ("node -e \"console.log(require('dayjs')('2020-02-03').year())\"", "2020"),
    },
    "python": {
        "files": {
            "main.py": "import json, ssl, sqlite3\nprint('py', sum(range(5)), json.dumps({'a': 1}))\n",
            "lib.py": "import requests\nprint('requests', requests.get('https://example.com').status_code)\n",
            "s1.py": "import os\nos.getcw",
            "s2.py": "import requests\nrequests.Sess",
        },
        "run": [("python3 main.py", "py 10")],
        "pack": "pip install requests",
        "library": ("python3 lib.py", "requests 200"),
        "commands": ("pip install cowsay && cowsay -t tool", "tool"),
        "suggest": [("s1.py", "getcwd"), ("s2.py", "Session")],
    },
    "c": {
        "files": {
            "main.c": "#include <stdio.h>\n#include <math.h>\nint main(void) {\n  printf(\"c %.0f\\n\", sqrt(144));\n  return 0;\n}\n",
            "main.cpp": "#include <iostream>\n#include <unordered_map>\n#include <string>\nint main() {\n  std::unordered_map<std::string, int> v{{\"a\", 1}, {\"b\", 2}};\n  std::cout << \"cpp \" << v.size() << std::endl;\n}\n",
            "lib.c": "#include <stdio.h>\n#include <zlib.h>\nint main(void) {\n  printf(\"bound %lu\\n\", compressBound(100));\n  return 0;\n}\n",
            "s1.c": "#include <stdio.h>\nint main(void) {\n  print",
            "s2.cpp": "#include <vector>\nint main() {\n  std::vector<int> v;\n  v.push_b",
            "s3.c": "#include <zlib.h>\nint main(void) {\n  compressB",
        },
        "run": [("clang main.c -lm -o ~/tmp/main && ~/tmp/main", "c 12"), ("clang++ main.cpp -o ~/tmp/mainpp && ~/tmp/mainpp", "cpp 2")],
        "library": ("clang lib.c -lz -o ~/tmp/lib && ~/tmp/lib", "bound"),
        "suggest": [("s1.c", "printf"), ("s2.cpp", "push_back"), ("s3.c", "compressBound")],
    },
    "rust": {
        "files": {
            "main.rs": "fn main() {\n    let v = vec![1, 2, 3];\n    println!(\"rust {}\", v.iter().sum::<i32>());\n}\n",
            "Cargo.toml": "[package]\nname = \"demo\"\nversion = \"0.1.0\"\nedition = \"2021\"\n\n[dependencies]\nfastrand = \"2\"\n",
            "src/main.rs": "fn main() {\n    fastrand::seed(7);\n    println!(\"cargo {}\", fastrand::u32(..) > 0);\n}\n",
        },
        "run": [("rustc main.rs -o ~/tmp/main && ~/tmp/main", "rust 6")],
        "library": ("cargo run", "cargo true"),
        "more": {
            "src/main.rs": "mod s1;\nmod s2;\nfn main() {}\n",
            "src/s1.rs": "fn a() {\n    let v = vec![1];\n    v.is_emp",
            "src/s2.rs": "fn b() {\n    fastrand::alphan",
        },
        "suggest": [("src/s1.rs", "is_empty"), ("src/s2.rs", "alphanumeric")],
    },
    "go": {
        "files": {
            "main.go": "package main\n\nimport \"fmt\"\n\nfunc main() {\n\tfmt.Println(\"go\", len(\"abc\"))\n}\n",
            "lib/lib.go": "package main\n\nimport (\n\t\"fmt\"\n\t\"github.com/google/uuid\"\n)\n\nfunc main() {\n\tfmt.Println(\"uuid\", len(uuid.NewString()))\n}\n",
            "s1/s1.go": "package s1\n\nimport \"fmt\"\n\nfunc a() {\n\tfmt.Printl",
            "s2/s2.go": "package s2\n\nimport \"github.com/google/uuid\"\n\nfunc b() {\n\tuuid.NewStr",
        },
        "run": [("go run main.go", "go 3")],
        "pack": "go mod init demo; go get github.com/google/uuid",
        "library": ("go run ./lib", "uuid 36"),
        "commands": ("go install golang.org/x/example/hello@latest && hello", "Hello"),
        "suggest": [("s1/s1.go", "Println"), ("s2/s2.go", "NewString")],
    },
    "lua": {
        "files": {
            "main.lua": "local t = {1, 2, 3}\nprint('lua', #t, _VERSION)\n",
            "util.lua": "local M = {}\nfunction M.double(n) return n * 2 end\nreturn M\n",
            "lib.lua": "local u = require('util')\nprint('double', u.double(21))\n",
            "s1.lua": "string.form",
            "s2.lua": "local u = require('util')\nu.doub",
        },
        "run": [("lua main.lua", "lua\t3")],
        "library": ("lua lib.lua", "double\t42"),
        "suggest": [("s1.lua", "format"), ("s2.lua", "double")],
    },
    "php": {
        "files": {
            "main.php": "<?php\necho 'php ', array_sum([1, 2, 3]), \"\\n\";\n",
            "s1.php": "<?php\nstr_repl",
        },
        "run": [("php main.php", "php 6")],
        "files_from_web": {"composer.phar": "https://getcomposer.org/download/latest-stable/composer.phar"},
        # From source, because api.github.com is not reachable from the emulator in Actions.
        "pack": "php composer.phar require psr/log --no-interaction --prefer-source",
        "library": ("php -r 'require \"vendor/autoload.php\"; echo \"psr \", Psr\\Log\\LogLevel::ERROR;'", "psr error"),
        "suggest": [("s2.php", "LogLevel"), ("s1.php", "str_replace")],
        "more": {"s2.php": "<?php\nuse Psr\\Log\\LogLe"},
    },
    "zig": {
        "files": {
            "main.zig": "const std = @import(\"std\");\npub fn main() void {\n    std.debug.print(\"zig {d}\\n\", .{1 + 2});\n}\n",
            "s1.zig": "const std = @import(\"std\");\npub fn main() void {\n    std.debug.pri",
        },
        "run": [("zig run main.zig", "zig 3")],
        # Zig starts programs with fork, which Android refuses 64-bit apps. On ARM there is no fork
        # and it uses clone, which is allowed: arm-packages.py checks that.
        "only_installs_here": True,
        "suggest": [("s1.zig", "print")],
    },
    "dart": {
        "files": {
            "main.dart": "void main() {\n  print('dart ${[1, 2, 3].length}');\n}\n",
            "pubspec.yaml": "name: demo\nenvironment:\n  sdk: ^3.0.0\ndependencies:\n  path: ^1.9.0\n",
            "bin/lib.dart": "import 'package:path/path.dart' as p;\nvoid main() => print('path ${p.join('a', 'b')}');\n",
            "bin/s1.dart": "void main() {\n  'a'.toUpperC",
            "bin/s2.dart": "import 'package:path/path.dart' as p;\nvoid main() {\n  p.basenameWith",
        },
        "run": [("dart run main.dart", "dart 3")],
        "pack": "dart pub get",
        "library": ("dart run bin/lib.dart", "path a/b"),
        "suggest": [("bin/s1.dart", "toUpperCase"), ("bin/s2.dart", "basenameWithoutExtension")],
    },
    "gleam": {
        "files": {
            "gleam.toml": "name = \"demo\"\nversion = \"1.0.0\"\n\n[dependencies]\ngleam_stdlib = \">= 0.44.0 and < 2.0.0\"\n",
            "src/demo.gleam": "import gleam/io\nimport gleam/string\n\npub fn main() {\n  io.println(string.uppercase(\"gleam ok\"))\n}\n",
        },
        "run": [("gleam run", "GLEAM OK")],
        "suggest": [("src/s1.gleam", "io.println")],
        "more": {"src/s1.gleam": "import gleam/io\n\npub fn a() {\n  io.print¦\n}"},
    },
    "swift": {
        "files": {
            "main.swift": "let v = [1, 2, 3]\nprint(\"swift \\(v.reduce(0, +))\")\n",
            "demo/Package.swift": "// swift-tools-version:5.9\nimport PackageDescription\nlet package = Package(\n  name: \"demo\",\n  dependencies: [.package(url: \"https://github.com/apple/swift-numerics\", from: \"1.0.0\")],\n  targets: [.executableTarget(name: \"demo\", dependencies: [.product(name: \"RealModule\", package: \"swift-numerics\")])]\n)\n",
            "demo/Sources/demo/main.swift": "import RealModule\nprint(\"pi \\(Double.cos(0) * Double.pi)\")\n",
            "s1.swift": "let word = \"a\"\nword.upperc",
        },
        "run": [("swiftc main.swift -o ~/tmp/main && ~/tmp/main", "swift 6")],
        "pack": "(cd demo && swift build)",
        "library": ("demo/.build/debug/demo", "pi 3.14"),
        "explain": "U=https://github.com/apple/swift-numerics; S=$(echo ~/versions/swift/*); echo A; git ls-remote $U 2>&1 | head -2; ls -la $S/bin/git*; ls -la ~/usr/bin/git*; ls -la $S/libexec/git-core 2>&1 | grep -i 'remote\\|git ' ; cat $S/bin/git | head -20; echo B; GIT_TRACE=1 $S/bin/git ls-remote $U 2>&1 | head -12; echo C; (unset GIT_EXEC_PATH; GIT_TRACE=1 $S/bin/git ls-remote $U 2>&1 | head -12); echo D; (grep ^export ~/usr/bin/swift > ~/tmp/e; . ~/tmp/e; unset GIT_EXEC_PATH; which git; GIT_TRACE=1 git ls-remote $U 2>&1 | head -12); echo E; (cd demo; GIT_TRACE=1 swift build 2>&1 | head -40)",
        "suggest": [("s1.swift", "uppercased")],
    },
    "ruby": {
        "files": {
            "main.rb": "puts \"ruby #{[1, 2, 3].sum}\"\n",
            "lib.rb": "require 'rainbow'\nRainbow.enabled = true\nputs \"gem #{Rainbow('x').red.length > 1}\"\n",
        },
        "run": [("ruby main.rb", "ruby 6")],
        "pack": "gem install rainbow",
        "library": ("ruby lib.rb", "gem true"),
        "commands": ("gem install lolcat && lolcat --version", "lolcat 1"),
    },
    "java": {
        "files": {
            "Main.java": "import java.util.List;\n\npublic class Main {\n  public static void main(String[] args) {\n    System.out.println(\"java \" + List.of(1, 2, 3).size());\n  }\n}\n",
            "Lib.java": "import com.google.gson.Gson;\n\npublic class Lib {\n  public static void main(String[] args) {\n    System.out.println(\"gson \" + new Gson().toJson(new int[]{1, 2}));\n  }\n}\n",
        },
        "run": [("java Main.java", "java 3"), ("javac -d out Main.java && java -cp out Main", "java 3")],
        "files_from_web": GSON,
        "library": ("java -cp gson-2.11.0.jar Lib.java", "gson [1,2]"),
    },
    "kotlin": {
        "files": {
            "main.kt": "fun main() {\n    println(\"kotlin ${listOf(1, 2, 3).sum()}\")\n}\n",
            "lib.kt": "import com.google.gson.Gson\nfun main() = println(\"gson \" + Gson().toJson(listOf(1, 2)))\n",
        },
        "run": [("kotlinc main.kt -include-runtime -d ~/tmp/main.jar && java -jar ~/tmp/main.jar", "kotlin 6")],
        "files_from_web": GSON,
        "library": ("kotlinc lib.kt -cp gson-2.11.0.jar -include-runtime -d ~/tmp/lib.jar && java -cp ~/tmp/lib.jar:gson-2.11.0.jar LibKt", "gson [1,2]"),
    },
    "perl": {
        "files": {"main.pl": "use strict; use List::Util 'sum'; use JSON::PP;\nprint 'perl ', sum(1, 2, 3), \"\\n\";\n"},
        "run": [("perl main.pl", "perl 6")],
        "pack": "yes '' | cpan -T Text::Trim",
        "library": ("perl -MText::Trim -e 'print \"trim [\", trim(\" a \"), \"]\"'", "trim [a]"),
    },
    "elixir": {
        "files": {
            "main.exs": "IO.puts(\"elixir #{Enum.sum([1, 2, 3])}\")\n",
            "lib.exs": "Mix.install([:jason])\nIO.puts(\"jason \" <> Jason.encode!([1, 2]))\n",
        },
        "run": [("elixir main.exs", "elixir 6")],
        "pack": "mix local.hex --force",
        "library": ("elixir lib.exs", "jason [1,2]"),
    },
    "haskell": {
        "files": {
            "main.hs": "main :: IO ()\nmain = putStrLn (\"haskell \" ++ show (sum [1, 2, 3 :: Int]))\n",
            "lib.hs": "import qualified Data.Map as M\nmain :: IO ()\nmain = print (M.toList (M.fromList [(1 :: Int, \"map\")]))\n",
        },
        "run": [("runghc main.hs", "haskell 6"), ("ghc -outputdir ~/tmp/hs -o ~/tmp/main main.hs && ~/tmp/main", "haskell 6")],
        "library": ("runghc lib.hs", "[(1,\"map\")]"),
    },
    "nim": {
        "files": {
            "main.nim": "import std/math\necho \"nim \", sum(@[1, 2, 3])\n",
            "lib.nim": "import stew/byteutils\necho \"stew \", toHex([1'u8, 255'u8])\n",
        },
        "run": [("nim c -r --hints:off --nimcache:$HOME/tmp/nim -o:$HOME/tmp/main main.nim", "nim 6")],
        "pack": "nimble install -y stew",
        "library": ("nim c -r --hints:off --nimcache:$HOME/tmp/nim2 -o:$HOME/tmp/lib lib.nim", "stew 01ff"),
    },
    "crystal": {
        "only": "aarch64",  # there is no package for the emulator's processor; arm-packages.py runs it
        "files": {
            "main.cr": "puts \"crystal #{[1, 2, 3].sum}\"\n",
            "shard.yml": "name: demo\nversion: 0.1.0\ndependencies:\n  radix:\n    github: luislavena/radix\n",
            "lib.cr": "require \"radix\"\ntree = Radix::Tree(Int32).new\ntree.add \"/a\", 7\nputs \"radix #{tree.find(\"/a\").payload}\"\n",
        },
        "run": [("crystal run main.cr", "crystal 6")],
        "pack": "shards install",
        "library": ("crystal run lib.cr", "radix 7"),
    },
    "deno": {
        "files": {
            "main.ts": "const n: number[] = [1, 2, 3];\nconsole.log('deno', n.length);\n",
            "lib.ts": "import dayjs from 'npm:dayjs';\nconsole.log('year', dayjs('2020-02-03').year());\n",
        },
        "run": [("deno run main.ts", "deno 3")],
        "library": ("deno run -A lib.ts", "year 2020"),
    },
    "bun": {
        "files": {
            "main.ts": "const n: number[] = [1, 2, 3];\nconsole.log('bun', n.length);\n",
            "lib.ts": "import dayjs from 'dayjs';\nconsole.log('year', dayjs('2020-02-03').year());\n",
        },
        "run": [("bun run main.ts", "bun 3")],
        "pack": "bun add dayjs",
        "library": ("bun run lib.ts", "year 2020"),
    },
    "markdown": {
        "files": {"s1.md": "# Notes\n\n## First part\n\ntext\n\n[see](#fir", "other.md": "# Other\n"},
        "suggest": [("s1.md", "first-part|First part|#first-part")],
    },
    "toml": {
        "files": {"Cargo.toml": "[package]\nname = \"demo\"\nversion = \"0.1.0\"\ndescrip"},
        "suggest": [("Cargo.toml", "description")],
        # The part of what LanguageServers.kt tells taplo that this file needs.
        "settings": {"evenBetterToml": {"schema": {"enabled": True, "catalogs": [], "associations": {".*Cargo\\.toml$": "https://www.schemastore.org/cargo.json"}}}},
    },
}
