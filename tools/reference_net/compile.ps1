$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$cpp = Join-Path $project 'engine\src\main\cpp'
$shared = Join-Path $project 'engine\src\main\shared\shaders'
$vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
$installation = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (-not $installation) { throw 'MSVC required' }
$vcvars = Join-Path $installation 'VC\Auxiliary\Build\vcvars64.bat'
$sources = @('bridge.cpp') + (@('lt_tables.cpp', 'lt_fast.cpp', 'overscan.cpp', 'filters.cpp', 'cam16.cpp') | ForEach-Object { Join-Path $cpp $_ })
$quoted = ($sources | ForEach-Object { '"' + $_ + '"' }) -join ' '
$command = '"' + $vcvars + '" >nul && cl /nologo /LD /std:c++20 /utf-8 /MT /O2 /EHsc /W1 /D_USE_MATH_DEFINES /I "' + $cpp + '" /I "' + $shared + '" ' + $quoted + ' /Febridge.dll'
Push-Location -LiteralPath $PSScriptRoot
try {
    & cmd.exe /d /c $command | Tee-Object -FilePath bridge.log
    if ($LASTEXITCODE -ne 0) { throw 'compile failed' }
} finally { Pop-Location }
