# Prepares a phone screenshot for Google Play: removes the status bar and keeps the image within 2:1
# by widening it with its own edge columns, so no app content is cut.
# Usage: pwsh -NoProfile -File scripts/crop-store-screenshot.ps1 -Source in.png -Destination out.png [-Top 112]
# Top is the first kept row; the Huawei YAL-L21 status bar ends above row 112.
param(
    [Parameter(Mandatory)][string]$Source,
    [Parameter(Mandatory)][string]$Destination,
    [int]$Top = 112
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$image = [System.Drawing.Bitmap]::FromFile((Resolve-Path $Source))
try {
    if ($Top -lt 0 -or $Top -ge $image.Height) { throw "Top $Top is outside the image." }
    $height = $image.Height - $Top
    $width = [Math]::Max($image.Width, [int][Math]::Ceiling($height / 2))
    $left = [int][Math]::Floor(($width - $image.Width) / 2)
    $right = $width - $image.Width - $left
    $result = [System.Drawing.Bitmap]::new($width, $height)
    $canvas = [System.Drawing.Graphics]::FromImage($result)
    try {
        $canvas.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::NearestNeighbor
        $canvas.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::Half
        $pixel = [System.Drawing.GraphicsUnit]::Pixel
        $canvas.DrawImage($image, [System.Drawing.Rectangle]::new($left, 0, $image.Width, $height),
            [System.Drawing.Rectangle]::new(0, $Top, $image.Width, $height), $pixel)
        if ($left -gt 0) {
            $canvas.DrawImage($image, [System.Drawing.Rectangle]::new(0, 0, $left, $height),
                [System.Drawing.Rectangle]::new(0, $Top, 1, $height), $pixel)
        }
        if ($right -gt 0) {
            $canvas.DrawImage($image, [System.Drawing.Rectangle]::new($left + $image.Width, 0, $right, $height),
                [System.Drawing.Rectangle]::new($image.Width - 1, $Top, 1, $height), $pixel)
        }
    } finally {
        $canvas.Dispose()
    }
    try {
        $result.Save($Destination, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $result.Dispose()
    }
} finally {
    $image.Dispose()
}
$check = [System.Drawing.Image]::FromFile((Resolve-Path $Destination))
try {
    if ($check.Height -gt 2 * $check.Width) { throw 'Prepared screenshot exceeds 2:1.' }
    "$Destination $($check.Width)x$($check.Height)"
} finally {
    $check.Dispose()
}
