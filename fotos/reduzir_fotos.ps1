param([string[]]$Paths)

# Reduz o tamanho (em KB) das fotos: 2, 4 ou 6 vezes menor. Cria copias numa pasta "reduzidas"; nao mexe nos originais.
Add-Type -AssemblyName System.Drawing

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Paths -or $Paths.Count -eq 0) { $Paths = @($here) }

Write-Host ""
Write-Host "=== Reduzir fotos ===" -ForegroundColor Cyan
Write-Host "  2 = fica umas 2x menor (boa qualidade)"
Write-Host "  4 = fica umas 4x menor (bom para mandar aqui no chat)"
Write-Host "  6 = fica umas 6x menor (menor ainda; textos pequenos podem ficar ruins)"
Write-Host ""
$f = Read-Host "Reduzir quantas vezes? (2, 4 ou 6)"
if ($f -notin @('2', '4', '6')) {
    Write-Host "Digite somente 2, 4 ou 6." -ForegroundColor Red
    exit 1
}
$n = [int]$f

$files = @()
foreach ($p in $Paths) {
    if (Test-Path -LiteralPath $p -PathType Container) {
        $files += Get-ChildItem -LiteralPath $p -File | Where-Object { $_.Extension -match '^\.(jpe?g|png|bmp)$' }
    } elseif (Test-Path -LiteralPath $p) {
        $files += Get-Item -LiteralPath $p
    }
}
if ($files.Count -eq 0) {
    Write-Host "Nenhuma foto (jpg, jpeg, png, bmp) encontrada." -ForegroundColor Yellow
    exit 0
}

$jpeg = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }

function Save-Jpeg($bmp, $path, $quality) {
    $ep = New-Object System.Drawing.Imaging.EncoderParameters(1)
    $ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, [long]$quality)
    $bmp.Save($path, $jpeg, $ep)
}

function Resize-Image($img, $scale) {
    $w = [int][math]::Max(1, [math]::Round($img.Width * $scale))
    $h = [int][math]::Max(1, [math]::Round($img.Height * $scale))
    $bmp = New-Object System.Drawing.Bitmap $w, $h
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
    $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $g.DrawImage($img, 0, 0, $w, $h)
    $g.Dispose()
    return $bmp
}

foreach ($file in $files) {
    # Nao reprocessa o que ja esta na pasta "reduzidas".
    if ($file.Directory.Name -eq 'reduzidas') { continue }
    $outDir = Join-Path $file.DirectoryName 'reduzidas'
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $out = Join-Path $outDir ($file.BaseName + '_x' + $n + '.jpg')

    $img = [System.Drawing.Image]::FromFile($file.FullName)
    try {
        $target = $file.Length / $n
        # Tamanho do arquivo cai mais ou menos com a area: reduzir a largura/altura por 1/raiz(n) da ~n vezes menos.
        $scale = 1 / [math]::Sqrt($n)
        $q = 85
        $size = 0
        for ($i = 0; $i -lt 8; $i++) {
            $bmp = Resize-Image $img $scale
            Save-Jpeg $bmp $out $q
            $w = $bmp.Width; $h = $bmp.Height
            $bmp.Dispose()
            $size = (Get-Item -LiteralPath $out).Length
            if ($size -le ($target * 1.15) -or $scale -lt 0.15) { break }
            $scale = $scale * 0.9   # ainda grande: diminui um pouco mais e tenta de novo
        }
        $kbOld = [math]::Round($file.Length / 1KB)
        $kbNew = [math]::Round($size / 1KB)
        Write-Host ("{0}: {1} KB -> {2} KB  ({3}x{4})" -f $file.Name, $kbOld, $kbNew, $w, $h)
    } finally {
        $img.Dispose()
    }
}

Write-Host ""
Write-Host "Pronto! As copias estao na pasta 'reduzidas' (ao lado das originais)." -ForegroundColor Green
