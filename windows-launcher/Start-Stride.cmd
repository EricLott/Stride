@echo off
setlocal
cd /d "%~dp0"
where node >nul 2>nul || (echo Install Node.js 22 or newer from nodejs.org, then open this launcher again. & pause & exit /b 1)
powershell.exe -NoProfile -Command ^
  "$ErrorActionPreference='Stop';" ^
  "if (!$env:OPENAI_API_KEY -and !$env:GEMINI_API_KEY) {" ^
  "  $key=Read-Host 'Enter OpenAI key or press Enter for Gemini (hidden)' -AsSecureString;" ^
  "  if ($key.Length) {" ^
  "    $env:OPENAI_API_KEY=[System.Net.NetworkCredential]::new('', $key).Password" ^
  "  } else {" ^
  "    $key=Read-Host 'Enter Gemini API key (hidden)' -AsSecureString;" ^
  "    $env:GEMINI_API_KEY=[System.Net.NetworkCredential]::new('', $key).Password" ^
  "  };" ^
  "  $key.Dispose()" ^
  "};" ^
  "if (!$env:OPENAI_API_KEY -and !$env:GEMINI_API_KEY) { throw 'A provider key is required for voice' };" ^
  "node ./start.mjs; exit $LASTEXITCODE"
pause
