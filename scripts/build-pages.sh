#!/bin/zsh
set -euo pipefail
cd "$(dirname "$0")/.."

clojure -M -m cljs.main -co build.edn -c tablet-to-tv.core
node --check public/app.js
node --check public/sw.js
node test/smoke.js

mkdir -p docs
for file in index.html styles.css app.js manifest.webmanifest sw.js; do
  cp "public/$file" "docs/$file"
  cmp "public/$file" "docs/$file"
done
# Serve the precompiled static site without Jekyll processing.
: > docs/.nojekyll
printf '\nTabletToTv is ready for GitHub Pages: docs/\n'
ls -lh docs/app.js
