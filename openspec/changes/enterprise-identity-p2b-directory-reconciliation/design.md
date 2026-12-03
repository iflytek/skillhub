# P2-B 飞书目录对账设计

## Casdoor 参考

对照本地 Casdoor `45d3e714f4bca00fc179d964bc5b3a4b57ce2f83`。

| 观察 | SkillHub 采用方式 |
|---|---|
| Syncer 按组织配置。Provider 把厂商数据转成内部对象，支持连接测试、手动拉取和定时任务。 | 保留组织内的来源配置和可替换读取层。第一版手动触发，保留重复运行与失败诊断。 |
| 飞书 Provider 用企业自建应用凭证换 tenant token，从根部门拉部门，再分页读直属人员，按 user_id 去重并转换字段。连接测试只换取 token。 | 应用身份读取。用明确配置的用户组范围，验证实际可读目标组及成员。仅凭 token 成功不能通过连接验收。 |
| 通用群组同步按名称新增和更新，群组失败后 RunSyncer 继续同步人员。只读适配器会禁用属于当前 Syncer、且在非空上游人员集合中缺失的既有账号。 | 使用连接限定的稳定外部 ID，保留原数据直到所需读取成功。成员缺失进入待确认差异，应用后只撤销本来源成员关系。 |
| 飞书适配器的 GetOriginalGroups 和 GetOriginalUserGroups 返回空集合，仍是占位。 | 试点验证真实通讯录用户组接口的权限、分页和直接用户关系。 |

源码：[Provider 契约](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_interface.go#L29)、[飞书人员读取](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_lark.go#L325)、[飞书群组占位](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_lark.go#L461)、[执行入口](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer.go#L353)、[缺失人员处理](https://github.com/XiaoSeS/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/syncer_sync.go#L163)。

## 首发来源与对象

飞书中国站的企业自建应用，限定在一个测试租户。优先选择一个普通通讯录用户组，例如「SkillHub 同步测试组」，包含两个测试账号。通过受限的应用授权读取所选组与所需人员基础字段。目录凭证由专用配置载入，应用只读。飞书 OAuth 登录、飞书消息群、动态用户组和部门成员展开保持各自边界。选择普通组可以原样验证 P2-A 的群组与直接用户关系。

| 读取步骤 | 官方契约 |
|---|---|
| 用 App ID 和 App Secret 换应用身份凭证 | [获取访问凭证](https://open.feishu.cn/document/server-docs/api-call-guide/calling-process/get-access-token) |
| 分页读取允许读取的通讯录范围，探测所选组 | [获取通讯录授权范围](https://open.feishu.cn/document/server-docs/contact-v3/scope/list)、[查询指定用户组](https://open.feishu.cn/document/server-docs/contact-v3/group/get) |
| 分页读取所选组的直接用户成员 | [查询用户组成员列表](https://open.feishu.cn/document/server-docs/contact-v3/group-member/simplelist)，使用用户类型查询 |
| 每批最多 50 人读取必要资料，核对所有成员 ID | [批量获取用户信息](https://open.feishu.cn/document/server-docs/contact-v3/user/batch)、[用户身份](https://open.feishu.cn/document/home/user-identity-introduction/introduction) |

接口、字段和分页约定也对照了[飞书官方 SDK](https://github.com/larksuite/oapi-sdk-go/blob/v3_main/service/contact/v3/resource.go)。用申请范围可控的应用标识验证权限。以连接绑定的飞书应用坐标和供应方稳定 ID 关联本地对象，用户第一版固定使用该应用下的 `open_id`，群组使用 `group_id`。换应用会改变用户坐标，需要明确重新绑定或迁移。邮箱、群名及登录 subject 不参与自动匹配。找不到成员资料时按范围或读取异常处理。在试点中验证这些条件，再确认实际接口权限组合。

## 管理流程与失败处理

组织详情提供「概览」「成员」「身份接入」。「身份接入」按权限在同一页从上到下展示登录连接和目录来源，两部分各自授权。SCIM 显示上游推送语义和连接状态。飞书显示当前连接状态，提供手动对账和该连接的运行记录入口。旧的登录、目录和运行记录直达链接仍能到达对应视图。

1. 管理员在组织内配置来源与允许对账的组。首次保存前实际读取目标组与所有成员，失败时可纠正组 ID 再保存。保存后可在页面复测。连接暂停时禁止预览和应用。对账连接与 SCIM 写入连接各自拥有自己的记录和凭证。
2. 发起对账以显式组 ID 作为范围，逐页读取成员及必要资料。飞书 HTTP 成功但业务码非零视为失败。只有收到有效的终止页、所有对象完成解析、读取范围与开始时一致，才生成可供确认的差异。分页缺失游标、重复游标、超限或局部异常均记录失败。
3. 保存 15 分钟有效的预览，携带组织、来源连接、配置版本、本地版本和差异。管理员可查看组、用户、直接边的变更。以最近一次成功应用的通讯录授权范围摘要为基准，范围变化时阻断本次对账。确认应用前重读完整快照。组元数据成员数、分页成员数、人员资料无法相互印证时阻断应用。
4. 写入时核对当前配置、连接状态和本地版本。预览过期或底层数据变动后提示重新对账。同一次应用可安全重试，目录事实与结果记录一起提交。删除候选只清理对应来源持有的直接边，保留平台账号、手工成员、其他来源数据和 Namespace 权限。
5. 在页面显示预览、失败、已应用和无差异等状态，文字指明待重试与权限问题。日志和报告仅保留必要计数、可追踪请求标识与脱敏错误。初版没有持续订阅的全局事件游标，分页 token 只对当前扫描有效。

飞书来源使用独立的 `FEISHU` Directory Connection，通过运行时配置绑定一个组织及企业自建应用。现有 SCIM endpoint 只接受 SCIM 连接自身的 bearer token。读取过程与数据库应用分离，以连接为事务与并发边界。历史保留最近 100 条运行记录。关闭试点保持已应用事实。已有飞书连接的库应继续使用支持 V137 的镜像。

## 验收顺序

先在本地以协议 fixture 验证分页、多页失败和冲突，随后用真实飞书测试组验证人员加入、资料更改及移出三种变化。Ego 在真实浏览器使用身份管理员身份完成配置、预览、确认、历史、暂停、恢复和重试，数据库验证写入范围。真实租户验收记录授权范围和业务前后结果，截图和日志避开凭证和人员隐私。
