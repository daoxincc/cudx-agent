# 基础服务回归测试用例

清单覆盖七个服务。每个编号对应一个测试类或一个重点方法，按编号核对结果。类级用例包含该类全部测试，AUTH-13 至 AUTH-15 是 AUTH-01 的独立检查点，汇总时只计一次。

在仓库根目录使用 Java 21、Maven 和隔离的 PostgreSQL 18 测试实例。AUTH-18、GW-02、GW-12、SYS-08、NTF-01 和 NTF-03 还需本机专用 Redis，使用 JVM 属性 `cudx.redis.test.port` 指定端口。通过 JVM 属性 `cudx.pg.test.url`、`cudx.pg.test.username`、`cudx.pg.test.password` 指定测试库，禁止连接业务库。按下方模块及入口替换占位符，执行 `mvn -B test -pl <模块> -am "-Dtest=<测试入口>" "-Dsurefire.failIfNoSpecifiedTests=false"`。逐项核对本次生成的 Surefire XML，缺报告、执行数量少于清单记录、失败、错误或跳过均不算通过。

数据库用例使用真实测试库。其他用例按各测试类配置使用模拟依赖或本地 HTTP 服务，未覆盖完整部署环境和真实多节点联调。

本轮复测审计服务，另跑调度和执行器相关的 37 个测试（不计入清单），使用 JDK 25.0.3，编译目标为 Java 21。审计服务 8 项共 30 个测试通过，其中 10 个连接隔离的 PostgreSQL 18，失败、错误和跳过均为 0。其他六个服务保留上次回归结果。清单累计 78 项，去重后 329 个测试，其中 57 个使用 PostgreSQL，14 个使用 Redis。

## 覆盖率与待验证场景

按项目 JaCoCo 配置统计，排除启动类、实体、DTO、VO、枚举、常量及配置属性类等。全量复测关闭历史数据追加。测试通过表示已执行的断言成立，覆盖率表示代码被执行的比例，两者均不能证明业务路径完整。

| 服务 | 测试数 | 行覆盖率 | 分支覆盖率 | 方法覆盖率 | 仍需验证的场景 |
| --- | ---: | ---: | ---: | ---: | --- |
| 认证 | 79 | 91.4% | 72.3% | 96.4% | 标准 OAuth2 端点并发续签、网络分区与进程异常退出 |
| 网关 | 41 | 84.7% | 62.3% | 93.4% | 真实注册中心与其他业务路由联调 |
| 系统 | 74 | 87.3% | 65.9% | 76.4% | 跨进程字典刷新和管理接口契约 |
| 通知 | 22 | 90.6% | 81.4% | 88.2% | 真实断网重连及跨进程重启 |
| 集成 | 53 | 90.1% | 67.3% | 99.4% | 跨进程调用与真实外部系统联调 |
| 文件 | 30 | 95.7% | 71.1% | 96.8% | 跨进程回收、真实存储联调和超限对象清理 |
| 审计 | 30 | 90.0% | 59.5% | 80.7% | 跨进程归档与进程崩溃恢复 |

以上测试数不包含公共模块的权限拦截器测试。认证和集成的接口测试使用 Spring 托管控制器与真实权限拦截器，业务服务使用模拟对象。文件回收测试使用真实数据库与模拟对象存储，其他节点认领状态由测试写入。实际多节点并发和端到端流程仍需单独验证。

### 测试执行核对

清单包含 75 个测试类的 322 个方法。授权策略的一个参数化方法运行 8 组数据，共计 329 次执行。类级核对会拒绝重复的完整用例名、漏跑方法及源码中不存在的结果。方法名按当前 JUnit 普通测试和参数化测试的声明格式识别。若引入动态测试、嵌套类或自定义报告命名，需同步调整核对规则。参数值的业务正确性仍需按场景核验。

本轮以固定种子 20270101 随机排列类和方法，模块仍串行执行。下方命令使用相同种子。单次乱序通过不能排除其他顺序下的共享状态问题。

### 批量复测

使用 PowerShell 7，在当前进程预先设置专用测试库的 `CUDX_PG_TEST_URL`、`CUDX_PG_TEST_USERNAME` 和 `CUDX_PG_TEST_PASSWORD` 环境变量，并将 `CUDX_REDIS_TEST_PORT` 设为本机隔离实例端口。下面的命令从清单提取模块和测试类，在同一次 Maven 构建中串行执行。Maven 按模块依赖排序，核对脚本按表格顺序逐项输出。

```powershell
$plan = Get-Content docs/BASE_SERVICE_TEST_CASES.md -Encoding utf8
$modules = $plan | ForEach-Object { if ($_ -match '^模块 `([\w/-]+)`') { $Matches[1] } }
$classes = $plan | ForEach-Object { if ($_ -match '\| `(\w+Test)` \|') { $Matches[1] } }
if (!$env:CUDX_PG_TEST_URL -or !$env:CUDX_PG_TEST_USERNAME -or !$env:CUDX_PG_TEST_PASSWORD) {
    throw "请先配置专用测试库"
}
if (!$env:CUDX_REDIS_TEST_PORT) {
    throw "请先配置本机专用 Redis 测试端口"
}
$since = [datetime]::UtcNow
mvn -B -fae test -pl ($modules -join ',') -am "-Dtest=$($classes -join ',')" `
    '-Djunit.jupiter.testclass.order.default=org.junit.jupiter.api.ClassOrderer$Random' `
    '-Djunit.jupiter.testmethod.order.default=org.junit.jupiter.api.MethodOrderer$Random' `
    '-Djunit.jupiter.execution.order.random.seed=20270101' `
    "-Djacoco.append=false" "-Dsurefire.failIfNoSpecifiedTests=false" "-Djunit.jupiter.execution.parallel.enabled=false" `
    "-Dcudx.pg.test.url=$env:CUDX_PG_TEST_URL" "-Dcudx.pg.test.username=$env:CUDX_PG_TEST_USERNAME" `
    "-Dcudx.redis.test.port=$env:CUDX_REDIS_TEST_PORT" "-Dcudx.pg.test.password=$env:CUDX_PG_TEST_PASSWORD"
$buildExit = $LASTEXITCODE
./scripts/check-base-reports.ps1 -Since $since -Coverage
if ($buildExit) { throw "Maven 构建失败" }
```

单项复测时，在 Maven 启动前记录 `$since`，仅执行对应入口，随后运行 `./scripts/check-base-reports.ps1 -Since $since -CaseId AUTH-13`，将编号替换为目标用例。结果列为各服务最近一次实测快照，脚本不会改写清单。

## 认证服务

模块 `cudx-platform/cudx-auth-service`

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| AUTH-01 | 正确、错误、空凭据和生产演示账号登录，切换组织、续签及退出 | 分别验证登录成败及登出审计，续签先保存新授权，单次消费原刷新令牌后移除旧授权，拒绝无效输入和未启用的授权方式，资料或签发失败时停止写入 | `AuthFacadeServiceImplTest` | 通过（12） |
| AUTH-02 | 传入其他授权方式、缺失参数或带空格的用户名 | 跳过无关请求，拒绝任一凭据缺失或空白，保留密码空格，规范化用户名及范围 | `PasswordGrantAuthenticationConverterTest` | 通过（3） |
| AUTH-03 | 分别使用未授权客户端、无效用户和有效凭据申请令牌 | 拒绝包含未登记范围的请求且不查询用户，成功保存完整授权，签发不完整不保存 | `PasswordGrantAuthenticationProviderTest` | 通过（5） |
| AUTH-04 | 按用户名或用户与组织加载正常、缺失、禁止访问的用户 | 权限映射正确，异常按场景区分 | `CudxUserDetailsServiceTest` | 通过（3） |
| AUTH-05 | 用内置测试样本验证受支持格式、空值及未知格式 | 支持的格式按预期比对，拒绝空值和未知格式 | `CudxPasswordEncoderTest` | 通过（3） |
| AUTH-06 | 登记短期、已过期会话，单个撤销及批量下线 | 剩余时长正确，保留并发新增索引，重试成功后其他实例已撤销的会话不重复计数 | `OAuth2SessionServiceTest` | 通过（7） |
| AUTH-07 | 模拟存储故障、恢复写入、再次故障和同一授权轮换 | 降级可读写和移除，旧令牌及旧快照不再命中 | `OAuth2SessionAndAuthorizationDegradationTest` | 通过（4） |
| AUTH-08 | 模拟首次启动、缓存命中、并发写入与存储异常 | 按配置初始化或复用，异常走降级路径 | `RsaKeyManagerTest` | 通过（2） |
| AUTH-09 | 保存和更新客户端，按编号或客户端标识查询 | 区分新增更新，过滤禁用记录与非法编号 | `MyBatisRegisteredClientRepositoryTest` | 通过（2） |
| AUTH-10 | 新建、更新、查找及移除用户同意记录 | 匹配客户端与用户组合，调用对应持久化操作 | `MyBatisAuthorizationConsentServiceTest` | 通过（2） |
| AUTH-11 | 实库更新和停用客户端、删除授权同意、验证有效期上下限、默认值及事务回滚 | 停用后不可读写，策略只改有效期且刷新时长不短于访问时长，事务失败回滚，授权同意精确删除 | `AuthCenterPostgresIntegrationTest` | 通过（13） |
| AUTH-12 | 遍历认证错误码 | 中英文消息均非空 | `AuthErrorI18nTest` | 通过（1） |
| AUTH-13 | 旧授权存在时切换组织 | 保存新授权之后才移除旧授权 | `AuthFacadeServiceImplTest#switchOrg_revokesOldSessionAndIssuesNewTokens` | 通过（1） |
| AUTH-14 | 切换组织时注入新授权保存异常 | 原授权未移除，未撤销会话，未记成功审计 | `AuthFacadeServiceImplTest#switchOrgKeepsOldSessionOnSaveFailure` | 通过（1） |
| AUTH-15 | 续签时注入新授权保存异常 | 错误向调用方传递且原授权未移除 | `AuthFacadeServiceImplTest#refreshKeepsOldSessionOnSaveFailure` | 通过（1） |
| AUTH-16 | 在 MockMvc 中调用登录、续签、切换组织、退出、下线及策略读写，分别使用匿名、只读和编辑身份 | 校验请求绑定及响应，拒绝请求不调用服务，成功与拒绝后均无上下文残留 | `AuthControllerContractTest` | 通过（6） |
| AUTH-17 | 通过真实过滤链访问发现文档、公钥、表单登录和令牌端点 | 公开元数据正确，表单保留防伪校验，拒绝非法范围及无效凭据，用户和服务身份、组织范围及授权记录正确 | `AuthorizationServerChainTest` | 通过（9） |
| AUTH-18 | 共享授权轮换、登记重试、并发下线、跨进程续签与 HTTP 重放、客户端断连恢复及刷新索引归属变更 | 同一刷新令牌仅一个请求成功，失败请求不遗留会话，断连恢复后旧令牌可重试，旧快照不能消费已变更归属的索引 | `AuthSharedStorageTest` | 通过（7） |

AUTH-18 连接专用 Redis。并发下线时，两个独立连接在读取同一批会话后同步，再执行删除。登记故障通过 Mockito 注入。

跨进程续签用例通过本机两个 JVM 调用 `AuthFacadeServiceImpl.refresh`，在双方都读到旧授权后放行。用户查询和令牌生成使用测试替身，授权与会话读写使用真实存储。断连用例在读取旧授权后停止写入端连接工厂，恢复后用原令牌重试。

HTTP 用例 `onlyOneHttpRefreshSucceeds` 启动两个仅监听本机随机端口的 Spring Boot 子进程，复用上述同步点、测试替身与真实存储。两个请求分别经过生产默认安全链、统一前缀与认证控制器。并发提交相同的 `POST /api/v1/auth/refresh` 后，预期一个返回 200，另一个返回 401 和 `auth.token.refresh_invalid`。向双方重放旧令牌均须返回相同的 401，最终仅保留成功方的授权索引和会话。未经过网关或标准 `/oauth2/token` 端点，未模拟服务端执行成功后响应丢失。

### 认证过滤链验证范围

测试通过 Spring 容器加载生产授权配置、密码编码器及 JWT 编解码器，使用内存客户端和授权仓库。用户查询、缓存和外部依赖由测试替代。下列检查均通过 MockMvc 发起，未经过网关。

| 前置条件与操作 | 核对结果 |
| --- | --- |
| 指定本地颁发地址，匿名请求发现文档及公钥 | 地址与令牌、公钥端点匹配，返回公钥且不含私钥指数 |
| 浏览器表单未带防伪令牌 | 返回 403，用户查询次数为零 |
| 客户端只登记 read、list，申请 read 和未登记范围 | 返回 400 及 invalid_scope，不查用户、不返回令牌 |
| 缺少密码或提交错误密码 | 分别返回 invalid_request 和 invalid_grant，前者不查用户，后者只查一次 |
| 申请 read 子集或省略范围 | 验签后核对用户、租户、组织及令牌编号，授权记录匹配子集，省略时使用登记范围 |
| 分别使用组织数量上限及上限加一的用户签发 | 前者直接携带组织，后者只携带引用，核对租户缓存键、排序内容和有效期 |
| 服务客户端只申请 list | 服务身份不含管理员权限，仅带 list 且不签发刷新令牌 |

## 网关服务

模块 `cudx-gateway`

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| GW-01 | 预检、内部路径与白名单重叠、有效和无效令牌请求 | 内部路径优先拦截，拒绝无效令牌，可信身份头由网关赋值 | `JwtAuthGlobalFilterTest` | 通过（7） |
| GW-02 | 权限版本相同、变化、撤销及依赖不可用时解析快照 | 按版本复用或刷新，回源期间撤销后不转发旧权限，复核一致的新权限可用，同版本并发共用在途查询，复核失败后可立即重试，明确拒绝或回源期间版本变化时不降级转发 | `GatewayAuthScopeResolverTest` | 通过（10） |
| GW-03 | 校验测试令牌，模拟会话查询超时及失败 | 正常会话通过，异常遵循配置 | `OAuth2JwtVerifierTest` | 通过（3） |
| GW-04 | 组合新旧会话策略开关 | 显式配置优先，兼容旧配置 | `OAuth2JwtPropertiesBindingTest` | 通过（4） |
| GW-05 | 加载内部路径、白名单和字段处理配置 | 绑定项与默认值符合配置 | `GatewayAuthPropertiesBindingTest` | 通过（2） |
| GW-06 | 发送普通请求、嵌套字段和错误输入 | 普通请求透传，合法字段还原，异常返回 400 | `RequestFieldDecryptGlobalFilterTest` | 通过（3） |
| GW-07 | 处理内置兼容格式样本，模拟存储不可用 | 兼容格式与明文按约定处理，降级仍可获取公钥 | `GatewayRsaKeyManagerTest` | 通过（2） |
| GW-08 | 处理来源地址、链路标识和含敏感参数的访问日志 | 规范化地址，日志记录请求链路标识并在写完后恢复调用方上下文，普通参数保留，令牌与客户端密钥脱敏，异常日志不附原始异常 | `GatewayCoreFiltersTest` | 通过（3） |
| GW-09 | 模拟业务、未找到、下游和未知异常 | 返回约定状态与错误响应 | `GatewayGlobalExceptionHandlerTest` | 通过（1） |
| GW-10 | 切换英文与默认语言 | 框架状态异常不回传内部原因，保留状态码并返回本地化错误信息 | `GatewayErrorI18nTest` | 通过（3） |
| GW-11 | 获取公钥并模拟上游读取失败 | HTTP 响应保留公钥元数据，读取错误向上传递 | `CryptoPublicKeyControllerTest` | 通过（2） |
| GW-12 | 启动两个网关进程访问系统管理路由，推进版本、删除会话及撤销权限 | 权限随版本刷新，内部路径返回 403，会话失效或快照撤销后返回 401，拒绝的请求均不转发 | `GatewayRoutingTest` | 通过（1） |

GW-02 在同一 JVM 内通过两个独立连接访问共享存储，使用本机 HTTP 服务模拟系统服务。节点 A 回源期间先发布新版本及撤销快照，再返回旧快照。节点 A 和节点 B 均须返回 401 且不调用下游。该用例的网关入口采用模拟交换对象和验签替身。

GW-02 的跨进程用例在子 JVM 运行权限解析器，父 JVM 在收到回源请求后更新用户版本、写入撤销快照并返回 503。子进程须拒绝旧声明，父进程通过鉴权过滤器读取撤销快照后须返回 401，两个进程合计只回源一次。

GW-02 的 HTTP 用例使用本机 Reactor Netty 监听随机端口，通过生产鉴权过滤器调用本机权限接口。校验正常响应、业务拒绝、HTTP 401、403 以及允许降级时的 503。收到 503 后，版本未变时允许转发，租户版本变化或复核失败时返回 401，且下游调用次数不增加。验签及下游处理使用替身，未加载完整路由表。

GW-12 启动两个仅监听本机随机端口的生产网关进程，加载应用路由表，以本机静态服务发现替代注册中心。认证公钥、系统权限快照及业务下游由本机 HTTP 服务模拟。使用临时签名令牌、真实验签与共享会话，核对两个节点命中缓存及并发刷新后下游收到的用户与权限。删除会话后验证拒绝，恢复会话后先确认两个节点均可转发，再推进版本并写入撤销快照，核对拒绝响应的错误标识和转发次数。子进程不计入父进程的覆盖率统计。

## 系统管理服务

模块 `cudx-platform/cudx-system-service`

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| SYS-01 | 实库修改可管理组织任职并分页，测试本人和受限角色 | 保留其他组织任职，越界变更不落库，查询按权限过滤 | `SystemUserDataScopePostgresTest` | 通过（6） |
| SYS-02 | 切换任职、修改密码、加载停用及有效用户快照，模拟续签二次查询缺失 | 强制校验目标组织与旧密码，快照反映权限状态，续签保持原租户 | `SystemAuthServiceImplTest` | 通过（11） |
| SYS-03 | 更新租户和用户版本，写入大组织集合及快照 | 版本变更带有效期，大集合按阈值存储 | `AuthScopeCacheServiceImplTest` | 通过（4） |
| SYS-04 | 变更角色权限、数据范围及共享角色 | 非法输入不改变状态，限制越权委派 | `SystemRoleServiceImplTest` | 通过（5） |
| SYS-05 | 新增、编辑、删除并分页查看跨组织用户 | 管理范围和角色委派受限，不回传无权查看的任职 | `SystemUserServiceImplTest` | 通过（7） |
| SYS-06 | 构建组织树，迁移子树及尝试循环挂载 | 保留所需祖先，级联更新路径并阻止成环 | `SystemOrgServiceImplTest` | 通过（4） |
| SYS-07 | 按授权获取菜单并级联删除 | 仅列可见菜单，关联数据按契约清理 | `SystemMenuServiceImplTest` | 通过（2） |
| SYS-08 | 修改字典类型及条目后读取缓存 | 级联关系正确，重复编码只加载一次，缓存命中不查库，版本刷新失败后由调度器自动补偿，跨实例删除与刷新生效，版本键有有效期，预热只计成功写入，旧补偿不会清除新失败，无效状态、缺失类型、重复值及跨租户写入被拒绝，损坏缓存可修复，版本竞争使用胜出值，翻译缺失回退 | `SystemDictServiceImplTest` | 通过（23） |
| SYS-09 | 模拟角色缓存命中、未命中、失效及用户名预热 | 正确回源、淘汰和批量返回 | `SystemCacheServicesTest` | 通过（2） |
| SYS-10 | 从多种来源解析参与人及发起人组织 | 过滤非活跃用户，按规则解析组织和上级 | `SystemInternalParticipantControllerTest` | 通过（3） |
| SYS-11 | 遍历系统错误码 | 中英文消息均非空 | `SystemErrorI18nTest` | 通过（1） |
| SYS-12 | 字典改名、默认项切换、并发编辑 | 子项同步更新，保留创建人，修改人记录用户编号，并发设置默认项后仅保留一个，目标被删除时回滚切换，省略翻译时保留并发更新 | `SystemDictPostgresTest` | 通过（6） |

SYS-08 在同一 JVM 使用两个服务实例和独立连接共享本机存储，验证首次读取、删除及全量刷新时的版本轮换、有效期和另一个实例读取的内容。数据库访问由模拟对象提供。

SYS-12 的审计用例使用 MockMvc 调用字典管理控制器，经过真实事务代理读写 PostgreSQL。测试注入用户上下文，未经过网关或权限拦截器。并发用例在同一进程使用两个独立 PostgreSQL 事务，缓存使用模拟对象。

## 消息通知服务

模块 `cudx-platform/cudx-notify-service`

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| NTF-01 | 实库重复写同一业务事件，跨用户和跨租户更新已读 | 同一事件返回相同编号，其他收件人未读数不变，部分写入失败整笔回滚，外层事务提交后才推送，消费组重建后同一记录不会重复入箱 | `NotifyServicePostgresIntegrationTest` | 通过（4） |
| NTF-02 | 重复持久化、模拟分发故障，分页和读删消息 | 幂等与降级符合预期，收件箱读删按条件生效 | `NotifyServiceImplTest` | 通过（3） |
| NTF-03 | 分页跨越第 206 项，整页后空页并注入死信处理失败 | 游标重置，死信写入失败不确认，后续成功消息独立确认，首次启动和停机期间积压的通知可消费，运行中流被清除后自动恢复 | `NotifyStreamConsumerTest` | 通过（4） |
| NTF-04 | 订阅、淘汰、跨租户心跳、推送、销毁连接及模拟消费组缺失 | 先进先出淘汰，按租户推送并仅关闭一次，成功落库后确认，空消息与坏消息不确认，缺组后执行重建 | `NotifySseHubAndStreamConsumerTest` | 通过（3） |
| NTF-05 | 调用收件箱、推送、全员和指定用户发送入口 | 请求参数与服务调用一致，全员名单去空去重后计数，无会话、参数缺失或全员名单不可用时拒绝操作 | `NotifyControllerTest` | 通过（7） |
| NTF-06 | 遍历通知错误码 | 中英文消息均非空 | `NotifyErrorI18nTest` | 通过（1） |

NTF-03 使用独立随机流，在同一进程先后启动两个消费者，验证保留消息的投递及确认。业务落库由模拟对象替代。已有消费组保留进度，组被删除后重建会重读仍保留的消息。NTF-01 联用真实消息流与数据库，验证无业务事件号时按流名和记录编号去重。升级前已入库且没有事件号的历史记录无法追溯去重。

## 外部集成服务

模块 `cudx-platform/cudx-integration-service`

INT-01 使用 Spring 代理的业务服务、随机租户和测试事务回滚。INT-14 至 INT-16 使用 MockMvc 和公共权限拦截器，模拟业务层，未经过网关。

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| INT-01 | 实库按租户、组织和本人范围分页查询端点及失败日志 | 仅返回授权记录，校验本人无组织日志与成功状态过滤 | `IntegrationServicePostgresIntegrationTest` | 通过（2） |
| INT-02 | 受控端点执行调试、重试及授权调用 | 未授权不写入，合法调用移除内部控制头 | `ControlledWriteEndpointGuardTest` | 通过（5） |
| INT-03 | 重放旧日志、已脱敏日志和含额外请求头日志 | 拒绝不完整重放，区分原文中的星号 | `IntegrationReplayTriStateTest` | 通过（2） |
| INT-04 | 触发限流与熔断后等待恢复 | 限制、熔断和恢复符合规则 | `IntegrationGuardServiceTest` | 通过（2） |
| INT-05 | 解析静态凭据并模拟授权服务正常与失败响应 | 正确装配认证，令牌可缓存及淘汰，失败可识别 | `AuthResolverTest` | 通过（3） |
| INT-06 | 模拟成功、业务失败、重定向、纯文本与网络异常 | 按规则提取结果并区分失败 | `RestProtocolAdapterTest` | 通过（4） |
| INT-07 | 校验目标地址、保留头、模板转义及日志脱敏 | 拒绝非法覆盖，转义和脱敏正确 | `RestProtocolAdapterSecurityTest` | 通过（4） |
| INT-08 | 模拟两种协议版本、错误响应及连接失败 | 提取正常结果，异常不记成功 | `SoapProtocolAdapterTest` | 通过（4） |
| INT-09 | 测试配置存取和脱敏字段合并 | 正常往返，展示时隐藏敏感值 | `SecretCryptoServiceTest` | 通过（3） |
| INT-10 | 系统和端点增删改查、调试、重试和异常调用 | 范围过滤、日志和异常处理与操作一致 | `IntegrationServiceImplTest` | 通过（6） |
| INT-11 | 加载默认与严格策略 | 配置绑定正确 | `IntegrationSecurityPropertiesBindingTest` | 通过（1） |
| INT-12 | 提取重复占位符及无占位符的模板 | 按顺序去重或返回空 | `TemplateRenderUtilTest` | 通过（2） |
| INT-13 | 遍历集成错误码 | 中英文消息均非空 | `IntegrationErrorI18nTest` | 通过（1） |
| INT-14 | 以流程设计、管理、调试身份调用端点接口 | 启用列表保留租户，分页默认值正确，管理与调试权限独立，参数正确传递 | `IntegrationEndpointControllerTest` | 通过（4） |
| INT-15 | 内部调用和端点发现传入空白、异租户或后台身份 | 登录用户继承当前租户，拒绝跨租户，保留后台调用语义 | `IntegrationInternalControllerTest` | 通过（4） |
| INT-16 | 系统增删改查、连接测试、日志筛选和重试 | 校验权限独立、租户和参数绑定，拒绝时不调用业务层 | `IntegrationManagementControllerTest` | 通过（6） |

## 文件服务

模块 `cudx-platform/cudx-file-service`

FILE-01 使用独立数据库连接模拟并发，批量扫描会认领测试库中到期的回收任务，必须使用专用实例。分享下载使用真实文件表，模拟凭据与对象存储，核对有效期参数、文件删除后失效和错误码。

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| FILE-01 | 实库查看文件列表并访问私有和其他租户文件，验证删除事务、锁冲突、过期接管、旧批次回写、活跃引用、临时分享及直传确认 | 按组织及本人过滤，拒绝越权，回收遵守事务、租约、退避和活跃引用约束，超限对象不激活，迟到确认不恢复已删除文件 | `FileServicePostgresIntegrationTest` | 通过（16） |
| FILE-02 | 模拟上传、秒传、预签名确认、下载、删除和超限文件 | 元数据正确，拒绝超限及不满足存储条件的请求 | `FileStorageServiceImplTest` | 通过（4） |
| FILE-03 | 重复绑定、替换、解绑并批量查询 | 去重后核验写入的文件和排序，先删后建，分组时排除已删除文件 | `FileBizRelationServiceImplTest` | 通过（3） |
| FILE-04 | 调用管理端及内部文件接口 | 请求参数、服务调用和返回值一致 | `FileControllerTest` | 通过（3） |
| FILE-05 | 分别使用相同与独立公开地址配置上传限制 | 按配置选择客户端并绑定文件限制 | `MinioPropertiesBindingTest` | 通过（3） |
| FILE-06 | 遍历文件错误码 | 中英文消息均非空 | `FileErrorI18nTest` | 通过（1） |

## 审计服务

模块 `cudx-platform/cudx-audit-service`

AUD-01 使用独立事务和 MockMvc 验证归档权限、租户保留期、三类归档文件及历史范围。同租户并发执行仅一轮写入文件。外层事务回滚后，本批文件和记录均清除，重试成功后文件保留。升级前须先执行 `deploy/postgres/init.sql` 中归档表的租户列和索引变更，原有混合批次保留空归属，不向租户展示。

定时归档仅处理任务所属租户。先升级调度端再启用新版归档执行器，缺少租户的旧请求会返回失败。各租户需分别配置任务。未指定 `retentionDays` 时使用租户策略，原有显式配置仍生效。AUD-01 还验证参数不能覆盖任务租户，以及执行结束恢复原上下文。

| 用例 | 前置与操作 | 预期结果 | 测试入口 | 结果 |
| --- | --- | --- | --- | --- |
| AUD-01 | 实库验证同会话、本人查询、策略并发首次保存、外部提交和回滚、归档权限、并发、文件回滚和任务租户 | 租户隔离，阈值受限，读取已提交策略，回滚不生效 | `AuditServicePostgresIntegrationTest` | 通过（10） |
| AUD-02 | 记录数据变更和事件，读取时间线和导出 | 敏感字段脱敏，轨迹和告警按规则记录 | `AuditServiceImplTest` | 通过（3） |
| AUD-03 | 模拟登录失败达到阈值、成功登录及导出 | 按规则告警，成功事件不触发失败告警，导出含水印 | `LoginAuditServiceTest` | 通过（4） |
| AUD-04 | 传入有效、空白及无效保留天数 | 缺失任务租户拒绝执行，失败批次上报调度失败，仅累计成功记录 | `AuditArchiveJobHandlerTest` | 通过（4） |
| AUD-05 | 归档三类数据，触发告警并导出 | 标记失败只清理本批文件，告警处理及带水印导出按规则完成 | `AuditArchiveAndAlertSupportTest` | 通过（4） |
| AUD-06 | 读取空链、完整与不一致的审计记录 | 空链返回初始值，完整性检查区分正常与异常 | `AuditHashChainSupportTest` | 通过（3） |
| AUD-07 | 解析常见浏览器和系统标识 | 识别对应客户端和系统 | `UserAgentParserTest` | 通过（1） |
| AUD-08 | 遍历审计错误码 | 中英文消息均非空 | `AuditErrorI18nTest` | 通过（1） |
