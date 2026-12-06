<#
.SYNOPSIS
    在上传 GitHub Secrets 之前，本地验证发版 keystore 和密码是否正确。

.DESCRIPTION
    与 .github/workflows/release.yml 的签名 job 做同样的事：
      1. keystore -> base64 -> 解码，确认往返后字节一致（CI 用的就是解码结果）
      2. keytool 校验 storePassword 和 alias
      3. apksigner 给本地未签名 APK 签名，校验 keyPassword
      4. 比对证书 SHA-256 与现有发版证书是否一致
    keystore 只读；临时文件在结束时删除。密码交互输入，不出现在命令行参数和历史里。

.EXAMPLE
    pwsh scripts/check-release-signing.ps1 -Keystore C:/keys/comix-release.jks
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Keystore,

    [string]$Apk = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\app-release-unsigned.apk'),

    # 与 release.yml 里的 EXPECTED_CERT_SHA256 保持一致
    [string]$ExpectedCertSha256 = 'ba0cf1f05aad8d64de479ca87ccde4b27030d10596fa4aa6252a2de30a30f406'
)

$ErrorActionPreference = 'Stop'

function Read-Secret([string]$Prompt) {
    $secure = Read-Host -AsSecureString -Prompt $Prompt
    [System.Net.NetworkCredential]::new('', $secure).Password
}

function Find-Tool([string]$Name, [string[]]$Candidates) {
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($c in $Candidates) { if ($c -and (Test-Path $c)) { return $c } }
    throw "找不到 $Name"
}

if (-not (Test-Path $Keystore)) { throw "keystore 不存在：$Keystore" }
if (-not (Test-Path $Apk)) { throw "未签名 APK 不存在：$Apk`n先运行 ./gradlew assembleRelease（不要放 keystore.properties）" }

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$buildTools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } |
    Select-Object -Last 1
if (-not $buildTools) { throw "在 $sdk 下找不到 build-tools" }
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$keytool = Find-Tool 'keytool' @(
    $(if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\keytool.exe' }),
    'C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe'
)

$work = Join-Path ([System.IO.Path]::GetTempPath()) "comix-sign-check-$([guid]::NewGuid().ToString('N'))"
New-Item -ItemType Directory -Path $work | Out-Null
$hadStorePassword = [bool]$env:COMIX_STORE_PASSWORD
$hadKeyPassword = [bool]$env:COMIX_KEY_PASSWORD

try {
    # 1. base64 往返
    $original = [System.IO.File]::ReadAllBytes((Resolve-Path $Keystore))
    $decoded = [Convert]::FromBase64String([Convert]::ToBase64String($original))
    $decodedPath = Join-Path $work 'release.jks'
    [System.IO.File]::WriteAllBytes($decodedPath, $decoded)
    $hashA = (Get-FileHash -Algorithm SHA256 -Path $Keystore).Hash
    $hashB = (Get-FileHash -Algorithm SHA256 -Path $decodedPath).Hash
    if ($hashA -ne $hashB) { throw 'base64 往返后 keystore 不一致' }
    Write-Host "[1/4] base64 往返一致（$($original.Length) 字节）" -ForegroundColor Green

    # 输入（已设置的环境变量优先，便于非交互测试）
    if (-not $env:COMIX_STORE_PASSWORD) { $env:COMIX_STORE_PASSWORD = Read-Secret 'storePassword' }
    $alias = if ($env:COMIX_KEY_ALIAS) { $env:COMIX_KEY_ALIAS } else { Read-Host -Prompt 'keyAlias' }
    if (-not $env:COMIX_KEY_PASSWORD) {
        $keyPassword = Read-Secret 'keyPassword（直接回车 = 与 storePassword 相同）'
        $env:COMIX_KEY_PASSWORD = if ($keyPassword) { $keyPassword } else { $env:COMIX_STORE_PASSWORD }
    }

    # 2. storePassword + alias（-J-Duser.language=en：keytool 的本地化报错在控制台里会乱码）
    $listOutput = & $keytool '-J-Duser.language=en' -list -keystore $decodedPath -alias $alias -storepass:env COMIX_STORE_PASSWORD 2>&1
    if ($LASTEXITCODE -ne 0) {
        Write-Host '[2/4] storePassword 或 alias 不对：' -ForegroundColor Red
        $listOutput | ForEach-Object { Write-Host "      $_" }
        $aliases = & $keytool '-J-Duser.language=en' -list -keystore $decodedPath -storepass:env COMIX_STORE_PASSWORD 2>&1
        if ($LASTEXITCODE -eq 0) {
            Write-Host '      storePassword 是对的，keystore 里的 alias 有：' -ForegroundColor Yellow
            $aliases | Where-Object { $_ -match 'PrivateKeyEntry' } | ForEach-Object { Write-Host "        $(($_ -split ',')[0])" }
        } else {
            Write-Host '      storePassword 本身就不对。' -ForegroundColor Yellow
        }
        exit 1
    }
    Write-Host "[2/4] storePassword 正确，alias '$alias' 存在" -ForegroundColor Green

    # 3. keyPassword：与 CI 相同的 apksigner 调用
    $signed = Join-Path $work 'signed.apk'
    $signOutput = & $apksigner sign --ks $decodedPath --ks-pass env:COMIX_STORE_PASSWORD `
        --ks-key-alias $alias --key-pass env:COMIX_KEY_PASSWORD --out $signed $Apk 2>&1
    if ($LASTEXITCODE -ne 0) {
        Write-Host '[3/4] 签名失败，多半是 keyPassword 不对：' -ForegroundColor Red
        # 只保留异常消息，去掉 Java 堆栈帧
        $signOutput | ForEach-Object { "$_" } | Where-Object { $_ -notmatch '^\s+(at |\.\.\. \d+ more)' } |
            ForEach-Object { Write-Host "      $_" }
        exit 1
    }
    Write-Host '[3/4] keyPassword 正确，签名成功' -ForegroundColor Green

    # 4. 证书指纹
    $certOutput = & $apksigner verify --print-certs $signed 2>&1
    $digests = @($certOutput | Select-String -Pattern 'certificate SHA-256 digest: ([0-9a-f]{64})' |
        ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique)
    if ($digests.Count -ne 1 -or $digests[0] -ne $ExpectedCertSha256) {
        Write-Host "[4/4] 证书不一致：得到 $($digests -join ', ')，期望 $ExpectedCertSha256" -ForegroundColor Red
        Write-Host '      这把 key 签出来的 APK 无法覆盖安装已发布的版本。' -ForegroundColor Yellow
        exit 1
    }
    Write-Host '[4/4] 证书指纹与已发布版本一致' -ForegroundColor Green
    Write-Host ''
    Write-Host '全部通过，可以用同样的值执行 gh secret set。' -ForegroundColor Green
}
finally {
    if (-not $hadStorePassword) { Remove-Item Env:COMIX_STORE_PASSWORD -ErrorAction SilentlyContinue }
    if (-not $hadKeyPassword) { Remove-Item Env:COMIX_KEY_PASSWORD -ErrorAction SilentlyContinue }
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
