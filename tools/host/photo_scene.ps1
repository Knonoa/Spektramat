# Windows x64, entirely offline. Recompile project sources; read existing raster dependencies only.
param([switch]$BuildOnly, [switch]$Expanded, [string]$Compare = '')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$out = Join-Path $root 'build\photo-scene'
$cpp = Join-Path $root 'engine\src\main\cpp'
$deps = Join-Path $root 'build\raster-host-contract'
$libs = 'raw\Release\rawlib.lib','lcms\Release\spektra_lcms.lib','tiff\libtiff\Release\tiff.lib','_deps\host_zlib-build\Release\zlibstatic.lib' | ForEach-Object {
    $path = Join-Path $deps $_
    if (!(Test-Path -LiteralPath $path)) { throw "Missing offline raster dependency: $path" }
    '"' + $path + '"'
}
$inc = @($cpp, "$root\engine\src\main\shared\shaders", "$cpp\third_party\libraw", "$cpp\third_party\libtiff\libtiff", "$cpp\third_party\lcms2\include", "$deps\tiff\libtiff", "$deps\_deps\host_zlib-src", "$deps\_deps\host_zlib-build") | ForEach-Object { '/I"' + $_ + '"' }
$src = 'lt_tables','lt_fast','overscan','filters','cam16','engine_image','raw_decode','raw_libraw','dng_opcodes','raster_precision' | ForEach-Object { '"' + $cpp + '\' + $_ + '.cpp"' }
$vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if (!$vs) { throw 'MSVC x64 tools required' }
New-Item -ItemType Directory -Force $out | Out-Null
$oldTmp=$env:TMP; $oldTemp=$env:TEMP
Push-Location $out
try {
    $env:TMP=$out; $env:TEMP=$out
    $flags = '/nologo /std:c++20 /utf-8 /O2 /MP4 /MD /EHsc /W1 /DNDEBUG /DLIBRAW_NODLL /D_CRT_SECURE_NO_WARNINGS /D_USE_MATH_DEFINES'
    $command = '"' + $vs + '\VC\Auxiliary\Build\vcvars64.bat" >nul && cl ' + $flags + ' ' + ($inc -join ' ') + ' "' + $PSScriptRoot + '\photo_scene.cpp" ' + ($src -join ' ') + ' /Fe:photo_scene.exe ' + ($libs -join ' ')
    & cmd.exe /d /c $command | Tee-Object -FilePath build.txt
    if ($LASTEXITCODE) { throw 'photo_scene compilation failed' }
    if (!$BuildOnly) {
        $opts = @()
        if ($Expanded) { $opts += '--expanded' }
        if ($Compare) { $opts += '--compare', $Compare }
        & python -B -u (Join-Path $PSScriptRoot 'photo_scene.py') @opts
        if ($LASTEXITCODE) { throw 'photo_scene failed; see statistics above' }
    }
} finally { $env:TMP=$oldTmp; $env:TEMP=$oldTemp; Pop-Location }
