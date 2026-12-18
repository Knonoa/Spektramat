# Build the optional native checker. match.py --engine <exe> calls it via binary pipes.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$dir = Join-Path $root 'build\color-match'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
$vs = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $vs) { throw 'Visual Studio C++ build tools are required' }
$vcvars = Join-Path $vs 'VC\Auxiliary\Build\vcvars64.bat'
$exe = Join-Path $dir 'verify_lut.exe'
$command = '"' + $vcvars + '" >nul && cl /nologo /std:c++20 /utf-8 /MD /O2 /EHsc /W3 /D_USE_MATH_DEFINES /I "' +
    $root + '\engine\src\main\cpp" "' + $PSScriptRoot + '\verify_lut.cpp" /Fo"' + $dir + '\verify_lut.obj" /Fe"' + $exe + '"'
& cmd.exe /d /c $command
if ($LASTEXITCODE -ne 0) { throw 'Could not compile verify_lut' }
Write-Host "Built $exe"
