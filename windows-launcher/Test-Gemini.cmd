@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Stride - isolated Gemini 4 Live check
echo This sends one synthetic workout request to Google. API charges may apply.
echo No microphone, real workout data, server changes or phone connection.
echo Press Enter without a key to cancel.
where node >nul 2>nul || (echo Node.js 22 or newer is required. & pause & exit /b 1)
powershell.exe -NoProfile -Command ^
  "$ErrorActionPreference='Stop';" ^
  "$key=Read-Host 'Google AI Studio key (hidden)' -AsSecureString;" ^
  "try {" ^
  "  if (!$key.Length) { Write-Host 'Canceled.'; exit 0 };" ^
  "  $env:GEMINI_API_KEY=[System.Net.NetworkCredential]::new('', $key).Password;" ^
  "  node ./check-gemini.mjs; exit $LASTEXITCODE" ^
  "} finally { $env:GEMINI_API_KEY=$null; $key.Dispose() }"
set "result=%errorlevel%"
pause
exit /b %result%
