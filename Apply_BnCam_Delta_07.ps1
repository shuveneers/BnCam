$ErrorActionPreference = 'Stop'
try {
    $root = $PSScriptRoot
    if ([string]::IsNullOrWhiteSpace($root)) { throw 'Projectmap kan niet worden bepaald.' }
    $core = Join-Path $root 'app\src\main\cpp\IspCore.cpp'
    $header = Join-Path $root 'app\src\main\cpp\PhysicalLumaDenoise.h'
    $shader = Join-Path $root 'app\src\main\cpp\vulkan\shaders\physical_luma_denoise.glsl'
    foreach ($file in @($core,$header,$shader)) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Bestand ontbreekt: $file. Pak de ZIP volledig in de BnCam-hoofdmap uit." }
    }
    $h = [System.IO.File]::ReadAllText($header)
    $g = [System.IO.File]::ReadAllText($shader)
    if (-not $h.Contains('adaptiveCoherentLuma') -or -not $g.Contains('adaptiveCoherentLuma')) {
        throw 'Delta 07 header/shader zijn niet volledig aanwezig. Pak de ZIP opnieuw uit.'
    }
    $source = [System.IO.File]::ReadAllText($core)
    $required = 'baselinePhysicalChroma.protectCoherentDetail = true;'
    if (-not $source.Contains($required) -or -not $source.Contains('if (neutralDefaultRaw)')) {
        throw 'IspCore.cpp wijkt af van de verwachte Delta 05-baseline. Geen wijziging geschreven.'
    }
    $setting = 'baselinePhysicalLuma.adaptiveCoherentLuma = neutralDefaultRaw && baselinePhysicalChroma.protectCoherentDetail;'
    if ($source.Contains($setting)) {
        Write-Host 'Delta 07 render-owner was al toegepast; niets opnieuw gewijzigd.' -ForegroundColor Green
        exit 0
    }
    $anchor = '    // Downstream covariance stays a conservative pre-filter prediction:'
    $count = $source.Split([string[]]@($anchor),[System.StringSplitOptions]::None).Count - 1
    if ($count -ne 1) { throw "IspCore-anker verwacht exact een keer, gevonden: $count. Geen wijziging geschreven." }
    $nl = if ($source.Contains("`r`n")) { "`r`n" } else { "`n" }
    $addition = '    // New luma coherency gate follows the exact Single Frame / Spectra OFF chroma authority.' + $nl +
                '    ' + $setting + $nl
    $modified = $source.Replace($anchor, $addition + $anchor)
    $backup = "$core.pre-bncam-luma07.bak"
    if (-not (Test-Path -LiteralPath $backup)) { [System.IO.File]::Copy($core,$backup) }
    $temp = "$core.bncam-luma07.tmp"
    [System.IO.File]::WriteAllText($temp,$modified,(New-Object System.Text.UTF8Encoding($false)))
    Move-Item -LiteralPath $temp -Destination $core -Force
    Write-Host 'Delta 07 toegepast. IspCore-back-up behouden.' -ForegroundColor Green
} catch {
    Write-Error $_
    exit 1
}
