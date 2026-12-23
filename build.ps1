# MotoEuiccEnvBypass build script (no Gradle)
# Reuses toolchain extracted in D:\MotoEuiccDiagnostic\toolchain
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$root = $PSScriptRoot
$tc   = "$root\toolchain"
$bt   = "$tc\bt37"
$androidJar = "$tc\platform-35\android.jar"
if (!(Test-Path $androidJar)) { throw "toolchain missing: run D:\MotoEuiccDiagnostic\build.ps1 first" }

# ---- resources + manifest（先于 kotlinc：需要生成 R.java） ----
Write-Host "== aapt2 =="
& "$bt\aapt2.exe" compile --dir "$root\app\res" -o "$root\out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
New-Item -ItemType Directory -Force -Path "$root\out\gen" | Out-Null
& "$bt\aapt2.exe" link -o "$root\out\base.apk" -I $androidJar `
    --manifest "$root\app\AndroidManifest.xml" "$root\out\res.zip" `
    --java "$root\out\gen" `
    --auto-add-overlay --min-sdk-version 26 --target-sdk-version 37
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# ---- compile R.java（供 Kotlin 引用资源 ID） ----
New-Item -ItemType Directory -Force -Path "$root\out\rclasses" | Out-Null
$rJava = @(Get-ChildItem "$root\out\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$jArgs = @("-encoding", "UTF-8", "-source", "8", "-target", "8", "-nowarn",
    "-classpath", $androidJar, "-d", "$root\out\rclasses") + $rJava
$jArgsFile = "$root\out\javac_args.txt"
$jArgs | Set-Content -Path $jArgsFile -Encoding ASCII
& javac "@$jArgsFile"
if ($LASTEXITCODE -ne 0) { throw "javac R failed ($LASTEXITCODE)" }

# ---- compile Kotlin ----
$cp = "$androidJar;$root\out\rclasses;$tc\shizuku-api.jar;$tc\shizuku-aidl.jar;$tc\shizuku-shared.jar;$tc\shizuku-provider.jar;$tc\androidx-annotation.jar"
New-Item -ItemType Directory -Force -Path "$root\out\classes" | Out-Null
$ktFiles = (Get-ChildItem "$root\app\src" -Recurse -Filter *.kt | ForEach-Object { $_.FullName })
Write-Host "== kotlinc =="
$argsFile = "$root\out\kotlinc_args.txt"
@("-jvm-target", "1.8", "-classpath", $cp, "-d", "$root\out\classes") + $ktFiles |
    Set-Content -Path $argsFile -Encoding ASCII
& "$tc\kotlinc\bin\kotlinc.bat" "@$argsFile"
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed ($LASTEXITCODE)" }

# ---- dex ----
New-Item -ItemType Directory -Force -Path "$root\out\dex" | Out-Null
$classes = @(Get-ChildItem "$root\out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }) +
           @(Get-ChildItem "$root\out\rclasses" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
Write-Host "== d8 =="
& java -cp "$tc\r8.jar" com.android.tools.r8.D8 --release --min-api 26 `
    --lib $androidJar --lib "$tc\androidx-annotation.jar" `
    --output "$root\out\dex" `
    @classes "$tc\kotlinc\lib\kotlin-stdlib.jar" "$tc\shizuku-api.jar" `
    "$tc\shizuku-aidl.jar" "$tc\shizuku-shared.jar" "$tc\shizuku-provider.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed ($LASTEXITCODE)" }

# ---- insert classes.dex ----
Push-Location "$root\out\dex"
& "$bt\aapt.exe" add "$root\out\base.apk" classes.dex | Out-Null
Pop-Location
if ($LASTEXITCODE -ne 0) { throw "aapt add failed" }

# ---- align ----
& "$bt\zipalign.exe" -f 4 "$root\out\base.apk" "$root\out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# ---- keystore ----
$ks = "$root\signing\debug.keystore"
if (!(Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -storepass android -keypass android `
        -alias androiddebugkey -dname "CN=MotoEuiccEnvBypass" -keyalg RSA -keysize 2048 -validity 10000
}

# ---- sign ----
Write-Host "== apksigner =="
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --out "$root\MotoEuiccEnvBypass.apk" "$root\out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

& "$bt\apksigner.bat" verify --print-certs "$root\MotoEuiccEnvBypass.apk" | Select-Object -First 4
Write-Host "APK OK: $root\MotoEuiccEnvBypass.apk"
