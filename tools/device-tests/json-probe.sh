#!/bin/bash
# Temporary: does the JSON server know tsconfig.json when it is told about it like the app does?
set -x
mkdir -p /tmp/j && cd /tmp/j && npm install --silent vscode-langservers-extracted
printf '{\n  "compilerOptions": {\n    "stri' > tsconfig.json
printf '{\n  "compilerOptions": {\n    "stri"\n  }\n}' > b.json; mkdir -p b; cp b.json b/tsconfig.json
S='["json/schemaAssociations",[{"fileMatch":["tsconfig.json"],"uri":"https://www.schemastore.org/tsconfig.json"}]]'
M='["json/schemaAssociations",{"tsconfig.json":["https://www.schemastore.org/tsconfig.json"]}]'
C='["workspace/didChangeConfiguration",{"settings":{"json":{"validate":{"enable":true},"schemas":[{"fileMatch":["tsconfig.json"],"url":"https://www.schemastore.org/tsconfig.json"}]}}}]'
P=$GITHUB_WORKSPACE/tools/device-tests/lsp_probe.py
for a in "[$S]" "[$M]" "[$C]"; do
  for f in "tsconfig.json 34" "b/tsconfig.json 34"; do
    LSP_AFTERWARDS="$a" timeout 40 python3 $P $f json strict node_modules/.bin/vscode-json-language-server --stdio; echo "::notice title=json::$? ${a:0:60} $f"
  done
done
