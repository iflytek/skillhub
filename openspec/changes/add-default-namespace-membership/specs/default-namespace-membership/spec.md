# 默认加入团队 Namespace

## Purpose

根据管理员启用的默认入会策略，为首次激活或首次完成组织身份绑定的账号提供可追溯的团队访问。通过审核明确范围的存量回填与来源级撤权，保护其他授权和组织隔离。

## ADDED Requirements

### Requirement: Configure and authorize enrollment policies

系统 SHALL 提供默认关闭的入会策略。每条策略显式指定适用范围及一个或多个现有 `ACTIVE`、`TEAM` Namespace。自动入会及回填只授予 `MEMBER`。同一目标同时最多归一条启用或暂停的默认入会策略管理。

#### Scenario: Upgrade with default settings

- **WHEN** 现有部署升级，管理员尚未开启功能并启用策略
- **THEN** 注册、企业绑定、登录和已有团队访问按原规则工作，系统不创建默认入会授权或自动回填。

#### Scenario: Configure an organization policy

- **WHEN** `ORG_OWNER` 配置其组织的策略，且本人是所有受影响目标的 Namespace `OWNER`
- **THEN** 系统允许其管理范围、目标、回填和撤权。增加目标要验证新目标权限，移除目标要验证原目标权限。

#### Scenario: Platform administrator explicitly chooses a deployment audience

- **WHEN** `SUPER_ADMIN` 配置部署级策略
- **THEN** 可显式选择一个或多个已配置的外部身份来源，或单独确认全部账号模式。外部来源按服务端配置的标识匹配。相同邮箱后缀、同一协议或刚添加的未选中提供方不会扩大范围。

#### Scenario: Reject policy conflicts and excessive roles

- **WHEN** 调用方无权，目标不存在、已归档或不是团队空间，目标已归另一条启用或暂停策略管理，或者请求 `ADMIN`、`OWNER`
- **THEN** 拒绝操作，策略及其授权保持原状。

#### Scenario: Configure default teams from enterprise onboarding

- **WHEN** 有权管理员从组织企业接入总览进入「新员工默认团队」
- **THEN** 可以为当前组织选择有权管理的团队并启用策略。启用后可单独发起「为已有员工补发权限」，进入存量预览与确认。详情提供策略修订、运行结果、重试和审计。无权管理员看不到对应写操作，直接访问仍按原权限规则拒绝。

### Requirement: Determine eligibility from verified identity and account state

系统 SHALL 从已提交的账号激活及企业 OIDC 关联事实判定入会资格。组织策略以当前组织、活跃成员与已验证绑定为准。部署级策略以首次激活及显式配置的范围为准。

#### Scenario: Existing platform account first binds to the organization

- **WHEN** 一个已有的活跃个人账号首次完成该组织的已验证 OIDC 绑定，且对应的组织成员关系已生效
- **THEN** 可以命中启用的组织策略。新账号在企业首登同时完成激活和绑定时也符合此条件，每个目标最多添加一次默认入会授权。

#### Scenario: Repeated login, relink or registration awaiting approval

- **WHEN** 用户重复登录、换绑、重新入职或恢复账号，或者注册仍在等待审批
- **THEN** 上述操作本身不会触发新的自动授权。首次批准待审批账号时，可以按保存的可信来源匹配部署级策略。来源未知只可能命中显式开启的全部账号模式。

#### Scenario: Identity mismatch or newly changed policy

- **WHEN** 同一人从其他组织登录、所用外部来源未列入策略、仅提供相同邮箱，或当前策略在资格事件发生后才启用
- **THEN** 不自动加入目标团队。需要为旧账号补授权时，走预览和确认回填。

### Requirement: Apply once and recover partial failures

系统 SHALL 在资格事件提交后做限时入会尝试。登录可独立完成，授权与成功审计在同一事务提交，失败或未完成项可查询并恢复。

#### Scenario: Read a team Skill on the first eligible session

- **WHEN** 符合策略的账号完成首个有效激活或组织绑定，正常的目标写入在响应前完成
- **THEN** 当前会话能在「我的命名空间」看到 `MEMBER` 并读取已发布 `NAMESPACE_ONLY` Skill 的 `SKILL.md`。资格事件回滚时没有新授权。

#### Scenario: Existing access remains independent

- **WHEN** 员工已有手工 `MEMBER`、`ADMIN` 或 `OWNER`，或者已有有效目录授权
- **THEN** 默认入会跳过该目标，不添加重复或备用授权。原授权后来被移除时，不会自动变成默认入会权限。

#### Scenario: Concurrent or interrupted execution

- **WHEN** 重复回调、回填与自动入会并发，某个目标失败，或进程在资格提交后中断
- **THEN** 成功目标仅写一次授权和对应审计。其他合格目标可独立完成，登录继续。重新执行仅处理同一策略修订下仍有效的未完成项。

### Requirement: Withdraw or restore access by its source

系统 SHALL 每次按当前授权来源判定默认入会权限，使来自企业和公共入口的会话得到一致的组织资格结果。仅改变该策略产生的权限。

#### Scenario: Temporary suspension and restoration

- **WHEN** 组织成员临时停用，之后同一成员记录以同一个仍受信任的身份绑定恢复，且策略授权未归档或明确撤回
- **THEN** 停用期间从该来源无权访问，即使账号仍可走公共登录。恢复后原授权可重新生效，无需创建一条新授权。独立授权按原规则计算。

#### Scenario: Departure, permanent binding change or explicit revocation

- **WHEN** 员工被移出组织、永久撤销或替换绑定，或者管理员显式撤回该人的默认入会权限
- **THEN** 旧授权不再生效。重新入职、换绑、恢复旧成员记录、旧任务重试和重复登录均不会恢复它。重新授予必须由有权管理员逐人明确确认。

#### Scenario: Pause or resume enrollment

- **WHEN** 管理员暂停策略或关闭默认入会的部署开关
- **THEN** 自动入会、回填及重试停止新增授权。已获权员工仍按当前资格判断。恢复新增能力不会自动重放暂停期间的资格事件或复活旧预览。

#### Scenario: Archive policy or remove scope

- **WHEN** 管理员请求归档策略、移除目标或移除部署级已选外部来源
- **THEN** 影响预览展示授权来源和人数。确认后相应策略授权终止，员工在原企业会话、原公共会话及其他受保护入口发起的新请求均无法继续使用该授权。手工和目录来源保持独立。解除来源限制或重新创建策略不复活旧授权。只有符合组织策略换代条件的新回填可以批量创建后继授权。

#### Scenario: Namespace slug is reused after an old target is removed

- **WHEN** 原目标已归档、迁移或移除，随后有另一个 Namespace 使用原来的 slug
- **THEN** 旧策略、回填预览与重试均不能为另一个 Namespace 写入或恢复授权。

### Requirement: Backfill an explicitly approved population

系统 SHALL 让管理员预览并确认存量账号的回填人群、目标、角色与影响。执行仅覆盖已确认的候选，并逐项核验当前状态。

#### Scenario: Verified organization population and existing accounts

- **WHEN** 管理员预览组织回填
- **THEN** 候选须是活跃账号，具备该组织的活跃成员关系和有效企业身份绑定。只有组织成员记录的账号被跳过。部署级选定来源回填要求匹配当前可验证的来源，全部账号模式须显式确认。保留账号、停用和已合并账号被排除。

#### Scenario: Review, confirm and retry without broadening the audience

- **WHEN** 管理员确认未过期且仍匹配当前策略修订的回填预览
- **THEN** 复用同一运行记录处理快照中的候选，显示待加入、已有权限、需重新确认和跳过原因。预览不写授权，之后新增的账号不进入旧名单，失败重试仅针对原名单。离职、换绑或被显式撤回默认入会权限的账号，须逐人重新选定并确认。其余历史终止默认沿用重授规则，组织策略换代场景另按下文约束。

#### Scenario: Authority or eligibility changes mid-run

- **WHEN** 回填确认前预览已过期、策略版本或操作者权限变化，或者执行过程中管理员失权、策略暂停、账号失效或团队归档
- **THEN** 失效确认不会启动写入。执行中停止后续不再授权的工作，按项记录已成功、已跳过和失败结果。已经成功的授权按策略生命周期及当前资格计算。

#### Scenario: Reclaim expired unconfirmed backfill previews

- **WHEN** 回填预览过期已满 24 小时且从未确认生成运行
- **THEN** 该预览不可再读取或确认。系统分批清理预览和账号与团队明细；对同一预览并发执行的确认和清理不得产生孤立运行或部分可见的快照。已确认批次的预览、结果、授权和审计继续保留。

### Requirement: Regrant access in an explicitly approved organization policy replacement

系统 SHALL 允许有权管理员在同一组织内显式从已归档的策略创建后继策略，并为前后策略共有的目标预览补发。批量补发仅适用于因前任策略归档而终止、身份资格未变且无尚未复核的逐人撤权限制的授权。预览、确认、执行和重试沿用当前管理权限、策略修订及资格检查。

#### Scenario: Confirm a replacement preview for still-eligible employees

- **WHEN** 管理员启用显式关联前任的后继策略，并确认一份新预览，其中员工账号、组织成员、有效企业绑定及其生命周期均与前任授权一致，团队是前后策略共有的同一 Namespace ID
- **THEN** 预览展示前后策略、团队和待补发影响，且预览与启用均不写入这批授权。仅依赖旧授权的员工在对应新授权提交前无法继续访问。确认后为合格项创建后继策略的 `MEMBER` 授权，前任授权保持终止。已存在其他有效权限的项显示已有访问，独立授权保持原状。

#### Scenario: Individual review restrictions take precedence over replacement

- **WHEN** 某账号曾被显式撤权且尚未逐人复核，员工离职后复用成员 ID、换绑，或无法证明归档原因及原成员和绑定的连续性
- **THEN** 该账号与团队记录不能随换代批量发放，预览显示原因。仅在当前资格成立且有权管理员为其另行确认后才能重新授予。后续归档或替换策略不能清除逐人限制。

#### Scenario: Confirm a mixed selection for individual review

- **WHEN** 管理员选定多个员工逐人复核，而其中一部分在新预览生成前已失去当前资格
- **THEN** 管理端指出失效选择，仅将新预览中仍符合重新确认条件的员工纳入重授确认。每条授权在执行时仍复查资格。

#### Scenario: Replacement cannot widen scope or replay old work

- **WHEN** 试图从异组织策略继承授权，目标只存在于新策略，旧空间的 slug 被其他空间复用，或确认及重试时身份资格、策略修订或操作者权限已经改变
- **THEN** 不为该项创建换代授权。新目标按普通资格及回填规则处理。旧预览和旧批次不进入后继策略，同一新批次的重复确认和重试不会重复授权。

### Requirement: Trace enrollment and revocation through authorized audit

系统 SHALL 记录策略调整、回填确认、重试、成功入会和撤权。历史读权限与当前管理范围一致。审计可按组织、账号、目标、策略修订、来源及结果定位。

#### Scenario: Distinguish the reason for access and never double count

- **WHEN** 管理员查看员工的团队权限或重放同一操作
- **THEN** 可区分默认入会、目录映射和手工授予，并看到有效、暂停、已撤及跳过原因。重复执行不重复记录成功授权。记录不含凭证、令牌或原始身份断言。

#### Scenario: Trace a replacement grant to its approval and predecessor

- **WHEN** 有权管理员查询通过策略换代补发的授权
- **THEN** 能查到旧策略及归档修订、新策略及确认修订、确认人、批次和发放结果，并看到旧授权仍处于终止状态。

#### Scenario: Retained history after permanent team deletion

- **WHEN** 原团队已永久删除，组织管理员访问包含该团队的历史
- **THEN** 按原团队 ID 校验当前所有权。历史记录继续保留，缺少团队所有权时拒绝读取对应详情，列表不展示该团队的受限历史。
