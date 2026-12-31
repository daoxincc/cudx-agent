# 核对本轮 Maven 报告。传入运行前记录的时间，防止历史报告误判为通过。
param(
    [Parameter(Mandatory)][datetime]$Since,
    [string]$CaseId
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$module = $null
$seen = @{}
$failed = @()
$total = 0
foreach ($line in Get-Content "$root/docs/BASE_SERVICE_TEST_CASES.md" -Encoding UTF8) {
    if ($line -match '^模块 `([\w/-]+)`') {
        $module = $Matches[1]
        continue
    }
    if ($line -notmatch '^\| ([A-Z]+-\d+) \|') { continue }
    $id = $Matches[1]
    if ($CaseId -and $CaseId -ne $id) { continue }
    if ($seen.ContainsKey($id) -or !$module -or $line -notmatch '\| `(\w+Test)(?:#(\w+))?` \|') {
        throw "用例编号重复或格式错误 $id"
    }
    $seen[$id] = $true
    $class = $Matches[1]
    $method = $Matches[2]
    $reports = @(Get-ChildItem -Path "$root/$module/target/surefire-reports/TEST-*.$class.xml" |
        Where-Object { $_.LastWriteTimeUtc -ge $Since.ToUniversalTime() })
    if ($reports.Count -ne 1) {
        Write-Output "$id 缺少唯一的本轮报告 $class"
        $failed += $id
        continue
    }
    $xml = [xml]::new()
    $xml.XmlResolver = $null
    $xml.Load($reports[0].FullName)
    $tests = @($xml.SelectNodes('/testsuite/testcase') |
        Where-Object { !$method -or $_.name -ceq $method })
    $bad = @($tests | Where-Object { $_.SelectSingleNode('failure|error|skipped') })
    if (!$tests.Count -or $bad.Count) {
        Write-Output "$id 未通过或未执行 $class $method $($bad.name -join ', ')"
        $failed += $id
        continue
    }
    # 全量运行时，重点方法已计入所属测试类。
    if (!$method -or $CaseId) { $total += $tests.Count }
    Write-Output "$id 通过 $($tests.Count)"
}
if (!$seen.Count) { throw "未找到匹配用例 $CaseId" }
if ($failed.Count) { throw "请检查用例 $($failed -join ', ')" }
Write-Output "通过 $($seen.Count) 项，共 $total 个测试"
