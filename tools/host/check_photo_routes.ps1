# Route guard: a photo result must enter the exact engine, never a table renderer.
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$source = Join-Path $project 'core\src\main\java'
$bad = Get-ChildItem -LiteralPath $source, (Join-Path $project 'app\src\main\java') -Filter '*.kt' -Recurse |
    Select-String -Pattern 'FilmEngine\.renderFast\s*\('
if ($bad) {
    $bad | ForEach-Object { Write-Error "$($_.Path):$($_.LineNumber): photo source calls renderFast" }
    exit 1
}

$photos = @(
    'com\spektra\latent\data\Printer.kt',
    'com\spektra\latent\data\Library.kt',
    'com\spektra\latent\data\PrintDesk.kt',
    'com\spektra\latent\tether\Monitor.kt',
    'com\spektra\latent\ui\darkroom\DarkroomState.kt'
)
foreach ($relative in $photos) {
    $file = Join-Path $source $relative
    $text = Get-Content -LiteralPath $file -Raw
    if ($text -notmatch 'FilmEngine\.develop(?:Float)?\s*\(') { throw "$relative has no full-engine photo route" }
    # The live USB monitor retains live metering; every saved-photo route
    # must use the central fixed-exposure policy, including restored recipes.
    if ($relative -notlike '*Monitor.kt' -and
        ($text -notmatch '\.photoOrder\s*\(' -or $text -match '\.order\s*\(')) {
        throw "$relative bypasses the saved-photo exposure policy"
    }
    if ($text -match 'FilmTables\s*\(|(?<!Photo)PreviewLut\.bake\s*\(' -or
        ($relative -notlike '*Monitor.kt' -and $text -match 'VideoLut\.bake\s*\(')) {
        throw "$relative constructs a table renderer for photographs"
    }
}

$stocks = Get-Content -LiteralPath (Join-Path $source 'com\spektra\latent\ui\Stocks.kt') -Raw
if ($stocks -match 'FilmEngine\.develop(?:Float)?\s*\(|Decoder\.decode\s*\(' -or
    $stocks -notmatch 'PhotoProxyStore' -or $stocks -notmatch 'PhotoLutCache') {
    throw 'Stock previews must share the floating proxy and cached photo LUTs'
}

$printer = Get-Content -LiteralPath (Join-Path $source 'com\spektra\latent\data\Printer.kt') -Raw
if ($printer -notmatch 'Decoder\.decode\(frame\.file, 0,' -or
    $printer -notmatch 'FilmEngine\.developFloat\s*\(' -or
    $printer -match 'library\.proxy\s*\(|PhotoLutCache|PhotoPreviewLut|PhotoProxyStore') {
    throw 'Export must reopen the full original and render directly to float32'
}

$compare = Get-Content -LiteralPath (Join-Path $source 'com\spektra\latent\gl\FilmPreview.kt') -Raw
if ($compare -match 'FilmTables\s*\(|FilmGpu\s*\(') {
    throw 'The original-photo comparison display must not construct film LUTs'
}

$camera = Get-Content -LiteralPath (Join-Path $source 'com\spektra\latent\camera\CameraRig.kt') -Raw
if ($camera -match 'FilmEffect\([^\r\n]*CameraEffect\.(PREVIEW|IMAGE_CAPTURE)') {
    throw 'The LUT CameraEffect must target video only; viewfinder uses a plain SurfaceProvider for RAW compatibility'
}
if ($camera -match 'startPhotoPreview|snapshotFrame|photoPreview|VideoLut\.bake') {
    throw 'CPU snapshot or video LUT fallback must not render the live photo viewfinder'
}
if ($camera -notmatch 'setSurfaceProvider\(GlCore\.executor, film\.direct\)') {
    throw 'Camera preview must feed its texture directly to the GPU SurfaceProvider'
}
$film = Get-Content -LiteralPath (Join-Path $source 'com\spektra\latent\gl\CameraFilm.kt') -Raw
if ($film -notmatch 'PreviewLut\.bake' -or $film -notmatch 'targets == CameraEffect\.VIDEO_CAPTURE') {
    throw 'The isolated preview cube and recording-only effect guard are required'
}
Write-Output 'PHOTO_ROUTE_FAILURES 0'
