# VicoFun 私密反馈服务

这是 Cloudflare Worker 和 SQLite Durable Object 组成的独立服务。Android 客户端仅在用户预览并确认发送时联网。服务将报告加密保存，私有 GitHub Issue 只接收随机编号。

## 离线测试

在本目录使用 Node.js 24 运行 `node --test`，无需安装依赖或登录。测试使用临时密钥、合成标识和内存 SQLite，模拟 Cloudflare 运行环境及 GitHub 请求。若设置 `FEEDBACK_FIXTURE`，只可指向 Android 测试生成的合成 JSON。离线通过不能证明线上权限、仓库可见性、资源额度或定时清理正常。

## 部署配置

自行部署时，先把 [Worker](src/worker.js) 的 `ORIGIN` 和 Android 的 `FeedbackClient.BASE` 指向同一受控 HTTPS 服务，保留客户端的 `/v1/` 路径。管理员工具复用 `ORIGIN`。检查 [wrangler.toml](wrangler.toml) 中的服务名、`REPORTS` 绑定、SQLite 迁移和日志设置。避免覆盖既有服务及数据。不要记录正文、请求头、IP 或凭据。

使用专用 GitHub App，仅安装到目标私有仓库，开启 Issues，仅授予 Issues 读写和必要的 Metadata 读取。限制协作者、通知接收者和自动化。通过 [Cloudflare Secrets](https://developers.cloudflare.com/workers/configuration/secrets/) 向 Worker 提供以下环境变量，切勿把实际值写入仓库、命令参数、客户端或日志。

| 变量 | 用途 |
| --- | --- |
| `GITHUB_APP_ID` | GitHub App 的十进制应用 ID |
| `GITHUB_INSTALLATION_ID` | 该应用在目标账号下的十进制安装 ID |
| `GITHUB_REPOSITORY` | 与 GitHub 返回的大小写完全一致的 `owner/repo` |
| `GITHUB_APP_PRIVATE_KEY` | GitHub App 的 PKCS#8 RSA PEM 私钥，至少 2048 位，保留换行 |
| `REPORT_KEY` | 独立随机 32 字节的标准 Base64。用于派生报告加密与索引密钥，轮换前暂停提交并处理未过期报告，避免丢失读取能力 |
| `ADMIN_BEARER` | 另一份独立随机 32 字节的小写十六进制文本，授权管理全部报告 |

部署新版本前先配置全部变量。配置缺失或格式无效时服务返回 503，管理员也无法访问。仅用合成报告核对私仓通知、授权下载、删除、过期和匿名拒绝。

## 接口和维护

- `GET /v1/health` 仅核对本地配置、密钥与绑定，不连接 GitHub。
- `POST /v1/reports` 接收最多 768 KiB 的 UTF-8 JSON，字段限制见 [schema.js](src/schema.js)。v1 的通用反馈使用 `kind=feedback`，兼容旧版 `bug` 和 `idea`，未填复现步骤时 `steps` 为空字符串。要求 `Content-Type: application/json; charset=utf-8` 和原始字节的小写十六进制 `X-Report-SHA256`。摘要校验一致性，不代表身份。成功返回 201 和编号、摘要。保留期内相同字节的已确认报告返回 200。409 表示结果待核实，请勿自动重试。
- 单地址每小时最多 24 次尝试、5 份新报告。按平台连接地址计算每小时变化的标签，仅在内存中计数，实例重启可能重置。全局每小时最多 600 次尝试、每天 60 份新报告。单地址已超尝试次数的请求不再扣全局次数。共享地址和分布式流量仍可能耗尽额度，请配置边缘限流和告警。
- 管理接口在 Worker 和存储层分别校验 Bearer。匿名或错误授权的列表、下载和删除均返回 404。通过密钥管理器将 `ADMIN_BEARER` 的值注入管理进程的 `FEEDBACK_ADMIN_BEARER`，不要在命令行中传递凭据。

```sh
node admin.mjs list
node admin.mjs get VF-xxxxxxxxxxxxxxxxxxxxxxxx
node admin.mjs delete VF-xxxxxxxxxxxxxxxxxxxxxxxx VF-xxxxxxxxxxxxxxxxxxxxxxxx
```

用同一个报告编号替换占位符，删除需重复输入编号。下载会校验摘要并独占写入已忽略的 `reports/`，请使用受保护的存储，限制同步，处理完及时清理。内容一律视为不可信，不执行源码、自动打开附件或转发给其他服务。

报告自创建起 7 天后拒绝读取，重复提交不延期。定时清理可能延迟，[平台恢复副本](https://developers.cloudflare.com/durable-objects/api/sqlite-storage-api/)可能保留更久。删除在线报告不会清除私仓编号、通知或管理员下载的副本。
