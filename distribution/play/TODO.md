# Vulkan Studio 上架前需要本人完成的事项

首发暂按个人开发者、手机、免费、无广告、无内购准备。最先落实账号、联系邮箱、服务域名和封测人员，其他材料已在[发布目录](README.md)。

## 现在可以开始

- [ ] 用个人 Google 账号进入 [Play Console](https://play.google.com/console/)，已有账号先确认注册日期和验证状态。新账号需一次性支付 25 美元，准备身份证明、真实地址、银行卡、电话和邮箱。新个人账号用 Play Console 手机应用在未 root 的实体手机上完成设备验证。个人法定姓名、国家或地区、开发者邮箱会公开。[注册要求](https://support.google.com/googleplay/android-developer/answer/6112435) · [公开资料](https://support.google.com/googleplay/android-developer/answer/13628312) · [设备验证](https://support.google.com/googleplay/android-developer/answer/14316361)
- [ ] 确定可公开且长期有人收件的个人支持邮箱、开发者公开名称、首发国家和地区。选择免费前确认同一条目以后不能转付费下载。[价格规则](https://support.google.com/googleplay/android-developer/answer/6334373)
- [ ] 如个人账号在 2023 年 11 月 13 日后创建，建议提前邀请 15–20 名有 Android 14 及以上设备的真实测试者。正式要求是至少 12 人连续加入封闭测试 14 天。内部测试不计入。[封测规则](https://support.google.com/googleplay/android-developer/answer/14151465)

## 签名和公开服务

- [ ] 确认 Play Console 中 `dev.vklab.lab` 的归属。保留历次发行包和老签名备份，核对真实发行证书。本机抽查的 0.17.1 预览包为 Android Debug。若签名不兼容，在测试设备上验证导出、回读和重新导入，通知老用户分别备份工程、运行文件等，切勿直接卸载。对话和登录状态不随工程 ZIP 迁移。[包名注册](https://support.google.com/googleplay/android-developer/answer/16761053) · [签名更新](https://developer.android.com/studio/publish/app-signing)
- [ ] 选择受你控制的 HTTPS 域名和可持久保存私有数据库的主机，确认 30 天举报保留期、日志、备份和处理负责人。按[服务说明](README.md#隐私网页和举报服务)部署或授权部署。用真实邮箱替换配置，在外网检查英文和中文隐私页面，提交一条合成举报并在服务端核对回执，再删除测试记录。以后定期处理举报和删除请求。
- [ ] 复核 [Vulkan 名称、图标和商标标注](https://www.khronos.org/legal/trademarks)、公开版 PICO Spatial SDK 及工具链和全部素材的再分发范围。公开下载与再分发许可需要分别核实。若 Spatial 许可暂未确认，可选用已有的无 Spatial 构建并相应更新文案与截图。核对各 AI 提供方登录、密钥使用和商店分发条款。
- [ ] 选定 Play App Signing 的应用签名方案，自己创建并备份独立上传密钥，用正式参数构建并签名。只在本地签名工具输入私钥口令。不要把私钥、密码、个人登录凭据、配对邀请或支付资料发到聊天或提交进仓库。

## 提交前

- [ ] 用[商店资料](listing)填应用名称、描述、类别、素材及支持邮箱。按[审核说明](REVIEW.md)确认广告、访问、隐私、数据安全、分级和目标受众等内容。提供符合服务商条款的可重复审核访问方式，不能借用本人账号和个人 API 密钥。按实际使用方式录制三类前台服务的操作视频，遮住所有邀请码和凭据。
- [ ] 使用 Play 内测签名版在 ARM64 真机和 16 KB 页环境验证安装、离线编译、图形显示、文件导出回读及老版本升级。若宣传头显功能，核对目标头显。本人实际检查涉及登录、配对、审批、相机和麦克风的接受、拒绝和撤销流程。
- [ ] 按账号要求发布封闭测试，保留真实反馈、修复和复测记录。达到要求后申请正式发布权限，再检查最终价格、国家、版本码和签名，提交生产审核。建议先小比例发布，观察崩溃和反馈。

如需继续协作，提供公开开发者名、支持邮箱、HTTPS 服务根地址、账号类型及注册日期、首发地区和老版公开证书指纹即可。涉及本人授权的步骤由本人完成。
