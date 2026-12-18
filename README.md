# 知微打印

配套 [知微纸单](https://github.com/araea/acumen/blob/master/docs/print.md) 的 Android 打印台。它只做一件事：让「这一批单该出了」和「纸真的出来了」对得上。

[下载最新版](https://github.com/araea/zhimei-print/releases/latest)

<p>
  <img src="docs/images/home.png" width="13%" alt="浅色石墨主题的待打印列表与打印包提示">
  <img src="docs/images/complete.png" width="13%" alt="纸单全部打印后的完成页：累计、本班、最近打印与清理入口">
  <img src="docs/images/printed.png" width="13%" alt="已打印按白班夜班分组，同种类排序单折叠为文件夹">
  <img src="docs/images/printed-expanded.png" width="13%" alt="展开文件夹查看同一供应商、同一部位的逐份纸单">
  <img src="docs/images/cleanup.png" width="13%" alt="清理已打印文件：推荐天数、多选清理与全部清理">
  <img src="docs/images/theme.png" width="13%" alt="主题与阅读的纸单预览、外观、配色、密度及对比度">
  <img src="docs/images/dark.png" width="13%" alt="深色墨蓝主题的列表">
</p>

*界面截图使用测试纸单数据。*

## 使用

扫描 `Download/知微纸单/` 下的 PDF 和知微打印包，按出单顺序选单。可以单份打印、合并多份、打开整包，或只补包内仍未打印的当前版本。多选默认合并为一个矢量 PDF，份数在「设置与诊断」里选择（1–5）；看板件配送单是随货标签，合并时始终只出 1 份。**需要核实实物后再确认出纸**：核对不发单，重试会再发单。完整流程见[使用细节](docs/usage.md)。

「已打印」按现场班次分组：白班 07:00–19:00、夜班 19:00–次日 07:00，凌晨仍归前一夜班；同一班次同一供应商、同一部位的排序单收成文件夹，点按展开，查找自动展开命中类，清理时可整类勾选。

打印方式可在「设置与诊断」切换：已配网的华为毕昇 X1 优先用智慧生活打印预览，跨网走远程打印，其他设备走系统打印。不会在一种方式失败时静默换机重发。实测边界见[X1 实测与判定依据](docs/verification.md)。

## 安装

下载 [GitHub Release](https://github.com/araea/zhimei-print/releases/latest) 中的 `ZhimeiPrint-<版本>.apk`，支持 Android 8.0 及以上。Android 11 起需「所有文件访问」来读写共享纸单目录；打印和确认无需 root。

## 文档

| 文档 | 内容 |
| --- | --- |
| [使用细节](docs/usage.md) | 打印包、合并任务、份数、核对失败、手动标记、状态失效 |
| [从纸单到出纸](docs/flow.md) | 出纸步骤、打印方式对比与边界 |
| [X1 实测与判定依据](docs/verification.md) | 同网、移动数据、取消与恢复、扫描性能 |
| [与知微的约定](docs/integration.md) | 共享状态文件、只读索引、清理规则 |
| [构建与设计](docs/build.md) | 构建、签名、设计约束、性能记录 |
| [3.6 设计与体验](docs/redesign-3.6.md) | 班次分组、文件夹信息层次、查找/清理联动与复核 |
| [3.7 修复与设计](docs/redesign-3.7.md) | 内容指纹版本识别、配送单复活根因、状态缓存与复核 |
| [更新记录](CHANGELOG.md) | 各版本变化 |

## 边界

- 已打印纸单与打印包可在「已打印」「打印包」页多选清理，或在设置里按推荐天数清理、全部清理；只删已核实出纸且未被任务占用的本地文件。纸单清理后在共享状态保留 120 天已清理墓碑，知微不会把同一份待出库纸单重新拉回。
- 版本校验优先使用纸单内容的 SHA-256 指纹：文件时间被重写但内容一致时自动保留已打印状态并同步状态时间，只有内容变化才重新进入未打印并标出「已更新」。
- 自动清理的保留天数来自索引字段 `pdf_keep_days`（0 表示关闭；旧索引按默认 14 天提示）。App 不改索引。
- 任务和确认记录保存在发起手机上，设备名由人填写，不跨手机同步。
- 现场合并限制 800 页、输入合计 64 MiB；未核对任务在私有目录保留 48 小时，过期或放弃不会添加打印记录。升级不导入旧合并清单。

升级保留已写入的历史；Android 11 起可由 root 自动授权文件访问。华为入口按 `com.huawei.smarthome.activity.PrinterLauncherActivity` 是否可用判断，实测智慧生活 17.0.5.313，未测出最低版本。
