# 核对本轮 Maven 报告。传入运行前记录的时间，防止历史报告误判为通过。
param(
    [Parameter(Mandatory)][datetime]$Since,
    [string]$CaseId,
    [switch]$Coverage
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$module = $null
$seen = @{}
$modules = [ordered]@{}
$classes = @{}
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
    if ($seen.ContainsKey($id) -or !$module -or $line -notmatch '\| `(\w+Test)(?:#(\w+))?` \| 通过（(\d+)） \|\s*$') {
        throw "用例编号重复或格式错误 $id"
    }
    $seen[$id] = $true
    $modules[$module] = $true
    $class = $Matches[1]
    $method = $Matches[2]
    $expected = [int]$Matches[3]
    if (!$method) {
        $key = "$module/$class"
        if ($classes.ContainsKey($key)) { throw "重复统计测试类 $key" }
        $classes[$key] = $true
    }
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
    # 单独运行某个方法也会生成类级报告，不能据此判定整个类通过。
    if ($tests.Count -lt $expected) {
        Write-Output "$id 执行数量不足 $class $method，清单要求 $expected，实际 $($tests.Count)"
        $failed += $id
        continue
    }
    # 参数化用例的名称包含参数签名和序号，按完整名称排重，再按方法名核对源码。
    $names = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $methods = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($test in $tests) {
        $testName = $test.GetAttribute('name')
        if (!$testName -or !$names.Add($testName)) { throw "$id 测试名称为空或重复 $class $testName" }
        [void]$methods.Add(($testName -split '\(', 2)[0])
    }
    if (!$method) {
        $sources = @(Get-ChildItem "$root/$module/src/test/java" -Recurse -File -Filter "$class.java")
        if ($sources.Count -ne 1) { throw "$id 无法定位唯一的测试源文件 $class" }
        # 当前七个模块使用普通及参数化 JUnit 方法，允许注解与声明间出现其他注解。
        $pending = $false
        foreach ($sourceLine in Get-Content -LiteralPath $sources[0].FullName -Encoding UTF8) {
            if ($sourceLine -cmatch '^\s*@(Parameterized)?Test\b') {
                if ($pending) { throw "$id 无法识别前一个测试声明 $class" }
                $pending = $true
            }
            if ($pending -and $sourceLine -cmatch '\bvoid\s+(\w+)\s*\(') {
                $pending = $false
                if (!$methods.Remove($Matches[1])) { throw "$id 缺少测试方法 $class $($Matches[1])" }
            }
        }
        if ($pending -or $methods.Count) { throw "$id 测试声明与报告不匹配 $class $($methods -join ', ')" }
    }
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
if (!$CaseId) {
    foreach ($name in $modules.Keys) {
        foreach ($source in Get-ChildItem "$root/$name/src/test/java" -Recurse -File -Filter '*Test.java') {
            $key = "$name/$($source.BaseName)"
            if (!$classes.ContainsKey($key)) { throw "清单缺少测试类 $key" }
        }
    }
}
Write-Output "通过 $($seen.Count) 项，共 $total 个测试"
if ($Coverage) {
    if ($CaseId) { throw "请在全量执行后核对模块覆盖率" }
    foreach ($name in $modules.Keys) {
        $report = Get-Item -LiteralPath "$root/$name/target/site/jacoco/jacoco.xml"
        if ($report.LastWriteTimeUtc -lt $Since.ToUniversalTime()) {
            throw "$name 覆盖率报告早于本轮测试"
        }
        $xml = [xml]::new()
        $xml.XmlResolver = $null
        $xml.Load($report.FullName)
        # 本工程按模块串行执行，每个模块仅应包含当前一次测试会话。
        if ($xml.SelectNodes('/report/sessioninfo').Count -ne 1) {
            throw "$name 覆盖率报告会话数异常，请关闭历史数据追加后重跑"
        }
        $metrics = foreach ($kind in 'LINE', 'BRANCH', 'METHOD') {
            $counter = $xml.SelectSingleNode("/report/counter[@type='$kind']")
            $count = [int]$counter.covered + [int]$counter.missed
            if (!$count) { throw "$name 缺少 $kind 覆盖率数据" }
            '{0} {1:F1}% ({2}/{3})' -f $kind, (100.0 * [int]$counter.covered / $count), $counter.covered, $count
        }
        Write-Output "$name  $($metrics -join '  ')"
    }
}
