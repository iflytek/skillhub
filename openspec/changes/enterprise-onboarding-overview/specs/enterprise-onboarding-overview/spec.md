# 企业接入总览

## Purpose

企业管理员可以在一个组织概览中判断登录、目录、员工首登及 Namespace 授权的进度，了解当前组织可以采取的下一步，并进入对应的管理区块。

## ADDED Requirements

### Requirement: Organization overview guides the viewer to existing management sections

系统 SHALL 在组织详情默认概览显示查看者有权读取的接入区块。存在有权执行的待办时，概览 SHALL 提供一条可执行的下一步，优先处理影响员工登录的阻断项。各区块入口 SHALL 定位到同一组织的既有管理区块，支持键盘操作和浏览器返回。

#### Scenario: An identity administrator opens a new organization

- **WHEN** 身份管理员打开允许配置企业登录及目录、尚无连接或映射的新组织
- **THEN** 总览显示相关项目尚未配置，主入口带管理员进入登录连接管理

#### Scenario: A viewer opens a linked section from the overview

- **WHEN** 查看者用键盘打开一个有权查看的管理入口，再使用浏览器后退
- **THEN** 打开时焦点到达该组织的目标区块标题，后退时返回同一组织的概览

### Requirement: Enterprise login reports connection state and observed session history separately

系统 SHALL 分别显示 OIDC 生效状态、活动版本的连接测试依据和已记录的成功企业登录。曾建立的企业会话 SHALL 按连接归属展示历史时间。缺少版本归属的记录 SHALL 仅用于证明该连接曾成功登录。暂停或试点关闭的连接 SHALL 显示当前限制。

#### Scenario: Connection configuration is ready but an employee has yet to sign in

- **WHEN** OIDC 连接已启用并且活动版本通过连接测试，SCIM 已有成员，组织还没有成功企业登录记录，Namespace 映射尚未应用
- **THEN** 总览同时显示连接已启用、已接收目录成员、暂无成功登录记录、映射待应用

#### Scenario: An employee completes enterprise sign-in and the connection is later revised

- **WHEN** 员工确认 OIDC 登录并成功建立企业会话，随后管理员启用新的连接版本
- **THEN** 总览保留该连接的历史登录记录，当前版本的实际登录结果仍为待确认

#### Scenario: Login is paused after a prior successful session

- **WHEN** 某连接有历史成功登录记录，之后连接被暂停或该组织的登录试点关闭
- **THEN** 总览显示当前不可登录，历史记录仍按原有权限可见

### Requirement: Directory overview reports results with source-specific semantics

系统 SHALL 分别显示各目录来源的连接状态与可核实结果。SCIM 的结果基于该连接下已接收的目录成员。飞书显示来源最近一次已记录的运行结果。关闭或暂停状态 SHALL 反映当前生效限制。

#### Scenario: SCIM and Feishu have different progress

- **WHEN** 组织的 SCIM 来源已接收成员，飞书来源最近一次运行预览待应用
- **THEN** 两个来源各自显示进度，SCIM 不显示由配置更新时间推算的同步时间，飞书显示待应用并可进入运行历史

#### Scenario: Feishu run status changes

- **WHEN** 飞书来源最新一次运行结果为无变化、已应用或失败中的任一状态
- **THEN** 总览显示对应的运行结果和可用历史入口

### Requirement: First-login overview distinguishes eligible members from pending registrations

系统 SHALL 对有首登管理权限的查看者区分可新建登记的成员与尚未使用的登记。暂停或移除成员、关闭目录供给等变化 SHALL 遵循现有登记与撤销权限。预授权消费状态只说明登记生命周期。

#### Scenario: Registration and employee confirmation are at different stages

- **WHEN** 组织分别有可新建登记的成员、持有待用登记的成员，以及已消费登记的成员
- **THEN** 第一类显示待登记，第二类显示待员工首登，已消费的登记不再计入待用。成功登录另由企业会话记录判定

#### Scenario: An existing registration remains withdrawable after provisioning is disabled

- **WHEN** 仅关闭目录供给，或已有登记的目录成员被暂停或移除，查看者仍具有该组织的首登管理权限
- **THEN** 总览保留待用登记及其管理入口，入口可撤销登记。关闭目录供给时不提供新建登记的下一步

### Requirement: Namespace overview distinguishes mappings from application runs

系统 SHALL 区分未配置映射、映射待首次应用、已有成功应用。映射状态和最近一次运行 SHALL 独立展示，保留最近成功应用证据。摘要 SHALL 表达可见映射的运行结果，具体访问权以资源授权检查为准。

#### Scenario: Preview or failure follows an earlier application

- **WHEN** 一个可见映射曾成功应用，之后一次运行完成预览或失败
- **THEN** 总览保留上一次成功应用，并显示最新运行结果。预览不推进成功应用时间

### Requirement: Overview enforces organization and resource permissions

系统 SHALL 在读取摘要前验证查看者对组织的访问，并按现有权限确定各区块可读数据和可执行入口。受限字段 SHALL 从响应省略。摘要 SHALL 仅返回展示所需的状态、统计、时间及导航上下文。

#### Scenario: The same organization is viewed by different roles

- **WHEN** 身份管理员、密钥管理员和审计员分别打开同一组织的概览
- **THEN** 各角色只看到获准查看的内容和可用操作。可轮换密钥的查看者能进入既有轮换区块，只有首登管理权限的查看者收到待用登记数据，Namespace 写入入口还需目标资源权限

#### Scenario: A viewer requests a different organization

- **WHEN** 查看者打开其无权访问的组织或在两个组织之间切换时收到先前请求的响应
- **THEN** 无权组织的摘要请求被拒绝且不返回区块数据，当前页面不显示其他组织的数据

### Requirement: An unavailable summary preserves usable sections

系统 SHALL 区分读取中、成功后的空状态、读取失败以及权限受限。单一区块的读取失败 SHALL 提供可重试反馈，其余成功且已授权的区块保持可用。刷新及从管理区块返回时 SHALL 按当前组织和查看者重新获取状态。

#### Scenario: One section fails to load

- **WHEN** 当前组织有权查看的目录区块读取失败，登录和 Namespace 区块读取成功
- **THEN** 目录区块显示读取失败及重试，成功区块及其入口继续可用。重试成功后以实际返回结果更新目录状态

#### Scenario: Overview is used in a narrow viewport

- **WHEN** 查看者在窄屏使用总览，或使用键盘逐项导航
- **THEN** 所有可见状态和入口可读、可操作，状态有文字标签，页面无需横向滚动即可完成导航
