# MotoEuiccDiagnostic build script (no Gradle)
# Toolchain: kotlinc 2.0.21 + build-tools r37 (aapt2/aapt/zipalign/apksigner)
#            + platform-35 android.jar + r8.jar(D8) + Shizuku jars
# Java 17 (Temurin) required in PATH.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$root = $PSScriptRoot
$tc   = "$root\toolchain"
$dl   = "$root\dl"
$bt   = "$tc\bt37"
$platform = "$tc\platform-35"

# ---- extract toolchain ----
if (!(Test-Path "$tc\kotlinc\bin\kotlinc.bat")) {
    Expand-Archive "$dl\kotlinc.zip" -DestinationPath $tc -Force
}
if (!(Test-Path "$bt\aapt2.exe")) {
    Expand-Archive "$dl\buildtools37.zip" -DestinationPath "$tc\bt37tmp" -Force
    Get-ChildItem "$tc\bt37tmp" -Directory | ForEach-Object { Move-Item $_.FullName $bt -Force }
}
if (!(Test-Path "$platform\android.jar")) {
    Expand-Archive "$dl\platform35.zip" -DestinationPath "$tc\p35tmp" -Force
    Get-ChildItem "$tc\p35tmp" -Directory | ForEach-Object { Move-Item $_.FullName $platform -Force }
}
$androidJar = "$platform\android.jar"
if (!(Test-Path $androidJar)) { throw "android.jar not found: $androidJar" }

# ---- compile Kotlin ----
$cp = "$androidJar;$tc\shizuku-api.jar;$tc\shizuku-aidl.jar;$tc\shizuku-shared.jar;$tc\shizuku-provider.jar;$tc\androidx-annotation.jar"
New-Item -ItemType Directory -Force -Path "$root\out\classes" | Out-Null
$ktFiles = (Get-ChildItem "$root\app\src" -Recurse -Filter *.kt | ForEach-Object { $_.FullName })
# kotlinc @argfile: one argument per line, no cmd/PS quoting pitfalls
$argsFile = "$root\out\kotlinc_args.txt"
@("-jvm-target", "1.8", "-classpath", $cp, "-d", "$root\out\classes") + $ktFiles |
    Set-Content -Path $argsFile -Encoding ASCII
Write-Host "== kotlinc =="
& "$tc\kotlinc\bin\kotlinc.bat" "@$argsFile"
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed ($LASTEXITCODE)" }

# ---- dex (app classes + kotlin stdlib + shizuku jars) ----
New-Item -ItemType Directory -Force -Path "$root\out\dex" | Out-Null
$classes = Get-ChildItem "$root\out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }
Write-Host "== d8 =="
& java -cp "$tc\r8.jar" com.android.tools.r8.D8 --release --min-api 26 `
    --lib $androidJar --lib "$tc\androidx-annotation.jar" `
    --output "$root\out\dex" `
    @classes "$tc\kotlinc\lib\kotlin-stdlib.jar" "$tc\shizuku-api.jar" `
    "$tc\shizuku-aidl.jar" "$tc\shizuku-shared.jar" "$tc\shizuku-provider.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }

# ---- resources + manifest ----
Write-Host "== aapt2 =="
& "$bt\aapt2.exe" compile --dir "$root\app\res" -o "$root\out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$bt\aapt2.exe" link -o "$root\out\base.apk" -I $androidJar `
    --manifest "$root\app\AndroidManifest.xml" "$root\out\res.zip" `
    --auto-add-overlay --min-sdk-version 26 --target-sdk-version 37
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# ---- insert classes.dex ----
Push-Location "$root\out\dex"
& "$bt\aapt.exe" add "$root\out\base.apk" classes.dex | Out-Null
Pop-Location
if ($LASTEXITCODE -ne 0) { throw "aapt add failed" }

# ---- align ----
& "$bt\zipalign.exe" -f 4 "$root\out\base.apk" "$root\out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# ---- keystore ----
$ks = "$root\out\debug.keystore"
if (!(Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -storepass android -keypass android `
        -alias androiddebugkey -dname "CN=MotoEuiccDiagnostic" -keyalg RSA -keysize 2048 -validity 10000
}

# ---- sign ----
Write-Host "== apksigner =="
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --out "$root\MotoEuiccDiagnostic.apk" "$root\out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

& "$bt\apksigner.bat" verify --print-certs "$root\MotoEuiccDiagnostic.apk" | Select-Object -First 6
Write-Host "APK OK: $root\MotoEuiccDiagnostic.apk"
