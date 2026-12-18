#!/usr/bin/env bash
# Run from inside the SketchBookBrushManager folder. Create an EMPTY repo first at https://github.com/new
set -e
[ -d .git ] || git init
git branch -M main
git add -A
git commit -m "SketchBook Brush Manager: backup, restore, safe folder copy"
git remote remove origin 2>/dev/null || true
git remote add origin https://github.com/Zixnano/SketchBookBrushManager.git
git push -u origin main
echo "Done. Watch the build: https://github.com/Zixnano/SketchBookBrushManager/actions"
