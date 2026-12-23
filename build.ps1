# Modified by dmamontov for tvOS Home.
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if ($env:JAVA_HOME) {
    $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
}

$SDK = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
$BT = "$SDK\build-tools\34.0.0"
$JAR = "$SDK\platforms\android-34\android.jar"

if (Test-Path "build") { Get-ChildItem -Path "build" | Remove-Item -Recurse -Force }
New-Item -ItemType Directory -Force -Path "build\gen", "build\classes", "build\dex" | Out-Null

& python tools\build\import_tv_catalog.py
if ($LASTEXITCODE -ne 0) { throw "TV catalog preparation failed" }

& "$BT\aapt2.exe" compile --dir src/main/res -o build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$BT\aapt2.exe" link -o build\unsigned.apk -I "$JAR" --manifest src/main/AndroidManifest.xml `
    --output-text-symbols build\R.txt --min-sdk-version 24 --target-sdk-version 34 `
    --version-code 1 --version-name "1.0.0" build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

& python tools\build\airplay.py prepare "$JAR"
if ($LASTEXITCODE -ne 0) { throw "AirPlay engine build failed" }
& python tools\build\compile_home.py "$JAR"
if ($LASTEXITCODE -ne 0) { throw "Home compilation failed" }

& jar cf build\classes.jar -C build\classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

& java -Xmx2g -cp "$BT\lib\d8.jar" com.android.tools.r8.R8 --release --min-api 24 --lib "$JAR" --no-data-resources --pg-conf tools\build\home.pro --output build\dex build\classes.jar build\airplay\engine.jar build\airplay\stdlib.jar
if ($LASTEXITCODE -ne 0) { throw "R8 failed" }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open((Resolve-Path "build\unsigned.apk").Path, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    Get-ChildItem -Path "build\dex\classes*.dex" | ForEach-Object {
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $_.FullName, $_.Name, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }

    # Package assets with POSIX forward slashes (Windows aapt2 -A writes backslashes which Android AssetManager cannot open)
    $noCompressExts = @(".jpg", ".jpeg", ".png", ".webp", ".gif", ".mp3", ".wav", ".ogg", ".mp4", ".webm")
    foreach ($directory in @("src/main/assets", "build/catalog")) {
        $assetsRoot = (Resolve-Path $directory).Path
        Get-ChildItem -Recurse -File -Path $assetsRoot | ForEach-Object {
            $rel = $_.FullName.Substring($assetsRoot.Length + 1).Replace('\', '/')
            $entryName = "assets/$rel"
            $existing = $archive.GetEntry($entryName)
            if ($existing) { $existing.Delete() }
            $ext = $_.Extension.ToLowerInvariant()
            $level = if ($noCompressExts -contains $ext) {
                [System.IO.Compression.CompressionLevel]::NoCompression
            } else {
                [System.IO.Compression.CompressionLevel]::Optimal
            }
            [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $_.FullName, $entryName, $level) | Out-Null
        }
    }
} finally {
    $archive.Dispose()
}

& python tools\build\airplay.py package
if ($LASTEXITCODE -ne 0) { throw "AirPlay native packaging failed" }
& python tools\build\native_pixels.py "$SDK"
if ($LASTEXITCODE -ne 0) { throw "Home pixel library build failed" }
& "$BT\zipalign.exe" -f 4 build\unsigned.apk build\aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$KS = "debug.keystore"
if (-not (Test-Path $KS)) {
    & keytool -genkeypair -keystore $KS -storepass android -keypass android -alias debug `
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvOS Home debug" | Out-Null
}

& "$BT\apksigner.bat" sign --ks $KS --ks-pass pass:android --key-pass pass:android `
    --out build\tvos-home.apk build\aligned.apk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Write-Host "Built build\tvos-home.apk"
