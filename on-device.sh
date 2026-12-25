cd $D || exit 1; mkdir -p home tmp proj
grep Seccomp: /proc/self/status; id -Z; getprop ro.build.version.release; uname -m
L=$D/ld-musl.so
export HOME=$D/home CLAUDE_CODE_TMPDIR=$D/tmp TMPDIR=$D/tmp DISABLE_AUTOUPDATER=1 CLAUDE_ENV_FILE=$D/env.sh SHELL=$D/bin/bash PATH=$D/bin:$PATH
unset LD_PRELOAD LD_LIBRARY_PATH
echo "=== shell"; $D/bin/bash -c 'echo bash $BASH_VERSION'
echo "=== start"; $L $D/claude --version; echo "exit $?"
u=$(id -u); mkdir -p $D/tmp/claude-$u $D/home/.claude/projects $D/home/.claude/sessions $D/home/.claude/backups  # on x86 the C library asks for mkdir, which Android blocks; on ARM it asks for mkdirat
cd proj
echo "=== not signed in"; $L $D/claude -p hello --output-format json </dev/null | cut -c1-400; echo
echo "=== reaches the real API, with a made-up key"; HTTPS_PROXY=$PROXY ANTHROPIC_API_KEY=not-a-key timeout 60 $L $D/claude -p hello --output-format json </dev/null | cut -c1-600; echo
echo "=== one tool call, against the stand-in"; ANTHROPIC_BASE_URL=http://127.0.0.1:9911 ANTHROPIC_API_KEY=fake timeout 90 $L $D/claude -p "make a file" --allowedTools Bash --output-format stream-json --verbose </dev/null | cut -c1-500; ls -la
echo "=== sign-in command"; $L $D/claude auth --help 2>&1 | head -20
