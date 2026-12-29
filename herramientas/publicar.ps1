<#
.SYNOPSIS
Prepara una versión de Lector de Documentos y, si se pide, la publica en GitHub.

.EXAMPLE
.\herramientas\publicar.ps1 -Version 1.1.0
Deja en salida\ el APK firmado y su suma SHA-256. No sube nada.

.EXAMPLE
.\herramientas\publicar.ps1 -Version 1.1.0 -Notas "Búsqueda más rápida" -Publicar
Además guarda el cambio de versión en git, lo sube y crea la publicación en GitHub.
Se puede ejecutar después del anterior con la misma versión.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^\d{1,9}\.\d{1,9}\.\d{1,9}$')]
    [string]$Version,
    [string]$Notas,
    [switch]$Publicar
)

$ErrorActionPreference = 'Stop'
$raiz = Split-Path -Parent $PSScriptRoot
$utf8 = New-Object System.Text.UTF8Encoding $false
$nombreNeutro = 'Lector de Documentos'
$correoNeutro = 'lector@example.invalid'
if (-not $Notas) { $Notas = "Versión $Version" }

function Assert-Exito([string]$Mensaje) {
    if ($LASTEXITCODE -ne 0) { throw $Mensaje }
}

function Get-Apksigner {
    $sdk = $env:ANDROID_HOME
    $locales = Join-Path $raiz 'local.properties'
    if (Test-Path -LiteralPath $locales) {
        $linea = Get-Content -LiteralPath $locales | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        if ($linea) { $sdk = ($linea -replace '^[^=]*=\s*', '') -replace '\\(.)', '$1' }
    }
    if (-not $sdk) { throw 'No encuentro el SDK de Android (local.properties o ANDROID_HOME).' }
    $ruta = Get-ChildItem -Path (Join-Path $sdk 'build-tools\*\apksigner.bat') |
        Sort-Object { [version]($_.Directory.Name -replace '[^\d.].*$', '') } | Select-Object -Last 1
    if (-not $ruta) { throw 'No encuentro apksigner en las build-tools del SDK.' }
    $ruta.FullName
}

function Invoke-Privacidad([string[]]$Opciones) {
    & python -I (Join-Path $PSScriptRoot 'comprobar_privacidad.py') @Opciones | Out-Host
    Assert-Exito 'La comprobación de privacidad no ha pasado. No se publica nada.'
}

function Test-Publicable {
    if (-not $repo) { throw 'Para publicar, rellena REPO_GITHUB en app\build.gradle.kts.' }
    $nombre = & git -C $raiz config --local user.name
    $correo = & git -C $raiz config --local user.email
    if ($nombre -ne $nombreNeutro -or $correo -ne $correoNeutro) {
        throw "Este repositorio debe usar la identidad local '$nombreNeutro' <$correoNeutro>."
    }
    $origen = & git -C $raiz remote get-url origin
    Assert-Exito 'El repositorio no tiene un remoto origin.'
    if ($origen -notmatch ('github\.com[:/]' + [regex]::Escape($repo) + '(\.git)?$')) {
        throw "El remoto origin no es $repo."
    }
    $cambios = & git -C $raiz status --porcelain | Where-Object { $_ -notmatch 'app/build\.gradle\.kts$' }
    if ($cambios) { throw 'Hay cambios sin guardar en git: el código publicado no sería el del APK.' }
    $visibilidad = & gh repo view $repo --json visibility --jq .visibility
    Assert-Exito 'No puedo consultar el repositorio con gh. Comprueba la sesión con: gh auth status'
    if ($visibilidad -ne 'PUBLIC') { throw "$repo no es público y la app no podría descargar la actualización." }
}

# --- Comprobaciones previas: nada cambia hasta que pasan todas ---
if (-not (Test-Path -LiteralPath (Join-Path $raiz 'firma.properties'))) {
    throw 'Falta firma.properties: sin la clave propia, el teléfono no aceptaría la actualización.'
}
$apksigner = Get-Apksigner

$gradle = Join-Path $raiz 'app\build.gradle.kts'
$original = [IO.File]::ReadAllText($gradle, $utf8)
if ($original -notmatch 'versionName = "([\d.]+)"') { throw 'No encuentro versionName en build.gradle.kts.' }
$actual = $Matches[1]
if ($original -notmatch 'versionCode = (\d+)') { throw 'No encuentro versionCode en build.gradle.kts.' }
$codigo = [int]$Matches[1]
if ([version]$Version -lt [version]$actual) { throw "La versión $Version es anterior a la actual ($actual)." }

$repo = ''
if ($original -match '"REPO_GITHUB",\s*"\\"([^"\\]*)\\""') { $repo = $Matches[1] }
if (-not $repo) { Write-Warning 'REPO_GITHUB está vacío: esta versión no sabrá buscar actualizaciones.' }
if ($Publicar) { Test-Publicable }

# Que los commits no muestren la zona horaria del equipo.
$env:TZ = 'UTC0'
$archivoNotas = [IO.Path]::GetTempFileName()
$correcto = $false
try {
    [IO.File]::WriteAllText($archivoNotas, $Notas, $utf8)
    Invoke-Privacidad '--autoprueba'
    Invoke-Privacidad '--notas', $archivoNotas

    # Repetir la misma versión no vuelve a subir versionCode.
    if ($Version -ne $actual) {
        $codigo++
        $nuevo = $original -replace 'versionName = "[\d.]+"', "versionName = `"$Version`"" `
            -replace 'versionCode = \d+', "versionCode = $codigo"
        [IO.File]::WriteAllText($gradle, $nuevo, $utf8)
    }

    Write-Host "Compilando $Version ($codigo)..."
    & (Join-Path $raiz 'gradlew.bat') -p $raiz ':app:testDebugUnitTest' ':app:assembleRelease' | Out-Host
    Assert-Exito 'Han fallado las pruebas o la compilación.'

    $compilado = Join-Path $raiz 'app\build\outputs\apk\release'
    $datos = (Get-Content -Raw -LiteralPath (Join-Path $compilado 'output-metadata.json') | ConvertFrom-Json).elements[0]
    if ($datos.versionName -ne $Version -or $datos.versionCode -ne $codigo) {
        throw "El APK compilado es $($datos.versionName) ($($datos.versionCode)), no $Version ($codigo)."
    }
    $firmado = Join-Path $compilado $datos.outputFile

    $certificados = & $apksigner verify --print-certs $firmado
    Assert-Exito 'El APK no está bien firmado.'
    $titulares = @($certificados | Where-Object { $_ -match 'certificate DN: ' } | ForEach-Object { $_ -replace '^.*certificate DN: ', '' })
    if (-not $titulares -or ($titulares | Where-Object { $_ -ne "CN=$nombreNeutro" })) {
        throw "El certificado de la firma debe tener como único dato CN=$nombreNeutro."
    }
    $huella = $certificados | Where-Object { $_ -match 'certificate SHA-256 digest' } | Select-Object -First 1

    Invoke-Privacidad '--notas', $archivoNotas, '--apk', $firmado

    $salida = Join-Path $raiz 'salida'
    New-Item -ItemType Directory -Force -Path $salida | Out-Null
    $apk = Join-Path $salida "lector-$Version.apk"
    Copy-Item -LiteralPath $firmado -Destination $apk -Force
    $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$apk.sha256", "$hash  lector-$Version.apk`n", $utf8)
    $correcto = $true

    Write-Host "APK:   salida\lector-$Version.apk"
    Write-Host "Suma:  $hash"
    Write-Host "Firma: $huella"

    if (-not $Publicar) {
        Write-Host 'No se ha publicado nada. Para hacerlo, repite la orden con -Publicar.'
        return
    }

    if (& git -C $raiz status --porcelain -- app/build.gradle.kts) {
        & git -C $raiz commit --quiet -m "Versión $Version" -- app/build.gradle.kts
        Assert-Exito 'git no pudo guardar el cambio de versión.'
        # El historial acaba de cambiar: se revisa antes de que salga del equipo.
        Invoke-Privacidad '--notas', $archivoNotas, '--apk', $apk
    }
    & git -C $raiz push origin HEAD
    Assert-Exito 'git no pudo subir los cambios.'
    $confirmacion = & git -C $raiz rev-parse HEAD
    & gh release create "v$Version" $apk "$apk.sha256" --repo $repo --target $confirmacion --title "v$Version" --notes-file $archivoNotas
    Assert-Exito 'gh no pudo crear la publicación. Los archivos siguen en salida\.'
} finally {
    if (-not $correcto) { [IO.File]::WriteAllText($gradle, $original, $utf8) }
    Remove-Item -LiteralPath $archivoNotas
}
