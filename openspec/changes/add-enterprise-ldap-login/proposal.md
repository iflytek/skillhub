# 组织 LDAP / Active Directory 登录

## Why

使用 OpenLDAP 或 Active Directory 的企业希望让员工通过现有目录凭证登录 SkillHub。#871 的接入须沿用已上线的企业身份关联、成员准入和企业会话撤销，否则同一员工会在不同登录方式下遇到不同的账号及授权规则。

## What Changes

- 将 LDAP 加入组织登录连接，支持配置、探测、激活、暂停和修订回退。仅允许部署方核准的目录地址，LDAP 默认关闭。
- 员工选择组织及 LDAP 连接，再提交目录凭证。OpenLDAP 以 `entryUUID`、AD 以 `objectGUID` 识别同一员工。允许已绑定员工及具有精确首登预授权的员工建立企业会话。
- 身份管理员按目录登录名查询唯一结果并确认首登登记。LDAP-only 员工可逐人生成待首登成员，由员工凭目录密码认领并创建平台账号。已有平台账号由本人重新验证本地密码和目录身份后显式绑定，冲突时保留原账号。
- 登录、绑定和连接探测共享严格的 TLS、秘密管理和网络约束。目录禁用时拒绝新认证，SkillHub 按组织、成员和连接状态重检已有企业会话。
- LDAP 首登和绑定不触发 #955 的组织默认入会。LDAP 目录导入与组同步、密码管理、全局 LDAP 直登及真实企业 OIDC + SCIM 试点采用独立变更。
- 首批协议为 LDAP 用户 bind，传输支持 LDAPS 和 StartTLS。CAS、SAML 和 Kerberos/SPNEGO 使用各自的协议入口与验收；已使用 Casdoor 的企业可通过现有 OIDC 连接接入。

## Capabilities

### New Capabilities

- `enterprise-ldap-login` — 组织 LDAP / AD 连接的管理、凭证验证、身份关联与企业会话。

### Modified Capabilities

已有 OIDC、SCIM、平台本地密码和公共 OAuth 的行为契约保持兼容。本变更扩展现有企业连接与会话实现。

## Impact

- `skillhub-auth` 的连接版本、协议适配、身份关联坐标与会话来源，`skillhub-app` 的连接管理、登录发现、认证、首登登记与绑定接口。
- Web 企业登录、连接管理和员工绑定界面，生成式 OpenAPI 类型与相关消费方。
- 连接版本数据升级、TLS 信任和受控目录访问配置，以及 OpenLDAP 和 AD 的隔离验收。
- 来源 [#871](https://github.com/iflytek/skillhub/issues/871)、[参考实现 #672](https://github.com/iflytek/skillhub/pull/672)、[参考实现 #437](https://github.com/iflytek/skillhub/pull/437)、[Casdoor LDAP 源码](https://github.com/casdoor/casdoor/blob/45d3e714f4bca00fc179d964bc5b3a4b57ce2f83/object/ldap_conn.go)。
