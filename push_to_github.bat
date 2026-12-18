@echo off
REM Run this from inside the SketchBookBrushManager folder.
REM First create an EMPTY repo named SketchBookBrushManager at https://github.com/new (no README).
where git >nul 2>nul || (echo Git is not installed. Get it from https://git-scm.com/download/win & pause & exit /b 1)
if not exist .git git init
git branch -M main
git add -A
git commit -m "SketchBook Brush Manager: backup, restore, safe folder copy"
git remote remove origin >nul 2>nul
git remote add origin https://github.com/Zixnano/SketchBookBrushManager.git
git push -u origin main
echo.
echo Done. Open https://github.com/Zixnano/SketchBookBrushManager/actions to watch the APK build.
pause
